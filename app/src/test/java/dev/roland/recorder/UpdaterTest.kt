package dev.roland.recorder

import android.app.Application
import android.content.pm.PackageInstaller
import dev.roland.recorder.update.NightlyCheck
import dev.roland.recorder.update.UpdateRequest
import dev.roland.recorder.update.UpdateState
import dev.roland.recorder.update.UpdateState.Step
import dev.roland.recorder.update.Updater
import dev.roland.recorder.update.Version
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.security.MessageDigest
import java.time.Duration
import java.time.ZonedDateTime
import kotlin.concurrent.thread

/** Runs the updater against a small server that answers like GitHub. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class UpdaterTest {
    private val app = RuntimeEnvironment.getApplication()
    private val busy = MutableStateFlow(false)
    private val apk = ByteArray(300_000) { it.toByte() }
    private val checksum = MessageDigest.getInstance("SHA-256").digest(apk).joinToString("") { "%02x".format(it) }
    @Volatile private var answer: String? = null
    @Volatile private var downloads = 0
    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val address = "http://127.0.0.1:${server.localPort}"

    private fun serve() {
        while (true) (try { server.accept() } catch (_: IOException) { return }).use { call ->
            val request = generateSequence(call.getInputStream().bufferedReader()::readLine).takeWhile { it.isNotEmpty() }.toList()
            val download = "/apk" in request.first()
            if (download) downloads++
            val body = if (download) apk else answer?.toByteArray()
            val head = "HTTP/1.1 ${if (body == null) "404 Not Found" else "200 OK"}\r\nContent-Length: ${body?.size ?: 0}\r\nConnection: close\r\n\r\n"
            call.getOutputStream().write(head.toByteArray() + (body ?: ByteArray(0)))
        }
    }

    init {
        thread(isDaemon = true) { serve() }
        shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName).versionName = "0.8"
        shadowOf(app.packageManager).setCanRequestPackageInstalls(true)
    }

    @After fun stop() = server.close()

    private fun updater() = Updater(app, busy, "$address/latest")

    private fun release(tag: String, sha256: String = checksum, attached: Boolean = true) {
        val asset = """{"name":"recorder.apk","state":"uploaded","size":${apk.size},"digest":"sha256:$sha256","browser_download_url":"$address/apk"}"""
        answer = """{"tag_name":"$tag","assets":[${if (attached) asset else ""}]}"""
    }

    private fun Updater.awaitState(wanted: (UpdateState) -> Boolean) = runBlocking { withTimeout(10_000) { state.first(wanted) } }
    private fun Updater.updateAndWait() = run { update(); awaitState { it.message != null } }

    @Test fun comparesVersions() {
        val sorted = listOf("0.5", "v0.5.1", "0.7", "0.10", "1.0").map { Version.parse(it)!! }
        assertEquals(sorted, sorted.shuffled().sorted())
        assertEquals(0, Version.parse("1.0")!!.compareTo(Version.parse("1")!!))
        for (odd in listOf("", "v", "nightly", "0.8-beta", "0..8")) assertNull(odd, Version.parse(odd))
    }

    @Test fun checksAtThreeAtNight() {
        fun hours(time: String) = NightlyCheck.untilNext(ZonedDateTime.parse(time)).toMinutes() / 60.0
        assertEquals(2.0, hours("2026-12-28T01:00+01:00[Europe/Berlin]"), 0.0)
        assertEquals(24.0, hours("2026-12-28T03:00+01:00[Europe/Berlin]"), 0.0)
        assertEquals(11.5, hours("2026-12-28T15:30+01:00[Europe/Berlin]"), 0.0)
        assertTrue(NightlyCheck.untilNext(ZonedDateTime.now()) > Duration.ZERO)
    }

    @Test fun announcesEachVersionOnce() = runBlocking {
        assertNull(updater().checkQuietly()) // Nothing is released yet.
        release("v0.8")
        assertNull(updater().checkQuietly())
        release("v0.9", attached = false)
        assertNull(updater().checkQuietly())
        release("v0.9")
        assertEquals("0.9", updater().checkQuietly())
        assertNull(updater().checkQuietly())
        assertEquals("0.9", updater().state.value.available) // The app still offers it after a restart.
        release("v0.10")
        assertEquals("0.10", updater().checkQuietly())
    }

    @Test fun staysQuietWithoutAConnection() = runBlocking {
        server.close()
        val updater = updater()
        assertNull(updater.checkQuietly())
        assertNull(updater.state.value.message)
        assertTrue(updater.updateAndWait().message!!.startsWith("Couldn't get the update"))
    }

    @Test fun saysWhenThereIsNothingToInstall() {
        assertEquals("You have the latest version", updater().updateAndWait().message)
        release("v0.7")
        assertEquals("You have the latest version", updater().updateAndWait().message)
        release("v0.9", attached = false)
        assertTrue(updater().updateAndWait().message!!.startsWith("Version 0.9 is out, but"))
        assertEquals(0, downloads)
    }

    @Test fun asksForPermissionBeforeDownloading() = runBlocking {
        shadowOf(app.packageManager).setCanRequestPackageInstalls(false)
        release("v0.9")
        val updater = updater()
        updater.updateAndWait()
        assertEquals(UpdateRequest.AllowInstalling, updater.requests.first())
        assertEquals(0, downloads)
    }

    @Test fun refusesADamagedDownload() {
        release("v0.9", sha256 = "0".repeat(64))
        assertTrue(updater().updateAndWait().message!!.startsWith("Couldn't get the update"))
        assertEquals(1, downloads)
        assertEquals(0, app.packageManager.packageInstaller.mySessions.size)
    }

    @Test fun waitsForRecordingsBeforeInstalling() {
        release("v0.9")
        busy.value = true
        val updater = updater()
        updater.update()
        updater.awaitState { it.step == Step.Waiting }
        assertEquals(0, app.packageManager.packageInstaller.mySessions.size)
        busy.value = false
        updater.awaitState { it.step == Step.Installing }
        updater.onResult(PackageInstaller.STATUS_FAILURE_ABORTED, null, null)
        assertEquals("The update wasn't installed", updater.awaitState { it.message != null }.message)
    }
}
