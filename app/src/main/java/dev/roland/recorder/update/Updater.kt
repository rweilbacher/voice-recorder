package dev.roland.recorder.update

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

data class UpdateState(
    /** The version that is running. */
    val installed: String = "",
    /** A newer version, if one is known. */
    val available: String? = null,
    /** What is happening now, or null. */
    val step: Step? = null,
    /** From 0 to 1, or null while nothing can be measured. */
    val progress: Float? = null,
    /** How the last attempt ended. */
    val message: String? = null,
) {
    enum class Step(val label: String) {
        Checking("Checking for a new version"),
        Downloading("Downloading"),
        Waiting("Installs once your recordings are finished"),
        Installing("Installing. The app closes when it's done."),
    }
}

/** What only the open app can do for an update. */
sealed interface UpdateRequest {
    /** Android only lets an app install something after the user allowed it in the settings. */
    data object AllowInstalling : UpdateRequest
    /** Android's own question whether to install the update. */
    data class Confirm(val intent: Intent) : UpdateRequest
}

/** Finds new versions of the app on GitHub and installs them. [busy] is true while an update would destroy work. */
class Updater(private val context: Context, private val busy: Flow<Boolean>, private val address: String = LATEST) {
    private val prefs = context.getSharedPreferences("update", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val checking = Mutex()
    private val installed = context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
    private var job: Job? = null

    private val _state = MutableStateFlow(UpdateState(installed, prefs.getString("available", null)?.takeIf(::isNewer)))
    val state = _state.asStateFlow()

    private val _requests = Channel<UpdateRequest>(Channel.CONFLATED)
    val requests = _requests.receiveAsFlow()

    private fun isNewer(version: String): Boolean {
        val other = Version.parse(version) ?: return false
        return other > (Version.parse(installed) ?: return false)
    }

    /** Looks for a new version. Returns it if the user hasn't been told about it yet. */
    suspend fun checkQuietly(): String? = try {
        val version = check()?.version?.toString()
        version?.takeIf { it != prefs.getString("announced", null) }?.also { prefs.edit().putString("announced", it).apply() }
    } catch (e: IOException) {
        Log.w(TAG, "Couldn't check for a new version", e)
        null
    }

    /** Makes up for nights when the phone was off or offline. */
    fun checkIfOverdue() {
        val since = System.currentTimeMillis() - prefs.getLong("checked", 0)
        if (since !in 0..OVERDUE_MS) scope.launch { checkQuietly() }
    }

    /** Returns the latest release if it's newer than this app and can be installed. */
    private suspend fun check(): Release? = checking.withLock {
        val latest = withContext(Dispatchers.IO) { fetchLatest() }
        val new = latest?.takeIf { it.apk != null && isNewer(it.version.toString()) }
        prefs.edit().putLong("checked", System.currentTimeMillis()).putString("available", new?.version?.toString()).apply()
        _state.update { it.copy(available = new?.version?.toString()) }
        if (latest != null && latest.apk == null && isNewer(latest.version.toString())) throw NotReadyException(latest.version)
        new
    }

    private fun fetchLatest(): Release? {
        val connection = open(address)
        try {
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            return when (val code = connection.responseCode) {
                HttpURLConnection.HTTP_OK -> Release.parse(connection.inputStream.use { it.readBytes().decodeToString() })
                HttpURLConnection.HTTP_NOT_FOUND -> null // Nothing has been released yet.
                else -> throw IOException("GitHub answered $code")
            }
        } catch (e: org.json.JSONException) {
            throw IOException("GitHub's answer makes no sense", e)
        } finally {
            connection.disconnect()
        }
    }

    /** Gets the latest version and installs it, if there is a newer one. */
    @Synchronized
    fun update() {
        if (job?.isActive == true) return
        job = scope.launch {
            try {
                show(UpdateState.Step.Checking)
                val release = check() ?: return@launch finish("You have the latest version")
                if (!context.packageManager.canRequestPackageInstalls()) {
                    finish("Allow Recorder to install apps, then tap Update now again")
                    _requests.send(UpdateRequest.AllowInstalling)
                    return@launch
                }
                val file = withContext(Dispatchers.IO) { download(release) }
                show(UpdateState.Step.Waiting)
                busy.first { !it }
                show(UpdateState.Step.Installing)
                withContext(Dispatchers.IO) { install(file) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: NotReadyException) {
                finish("Version ${e.version} is out, but its file isn't ready yet. Try again in a few minutes.")
            } catch (e: IOException) {
                Log.e(TAG, "Updating failed", e)
                finish("Couldn't get the update. Check your connection and try again.")
            } catch (e: Exception) {
                Log.e(TAG, "Updating failed", e)
                finish("Couldn't install the update")
            }
        }
    }

    private fun show(step: UpdateState.Step, progress: Float? = null) =
        _state.update { it.copy(step = step, progress = progress, message = null) }

    private fun finish(message: String?) = _state.update { it.copy(step = null, progress = null, message = message) }

    private suspend fun download(release: Release): File {
        val apk = release.apk!!
        val dir = File(context.cacheDir, "update").apply { mkdirs() }
        val target = File(dir, "${release.version}.apk")
        if (target.length() == apk.size && matches(target, apk)) return target // Android's question was dismissed the last time.
        dir.listFiles()?.forEach { it.delete() }
        show(UpdateState.Step.Downloading, 0f)
        val connection = open(apk.address)
        try {
            if (connection.responseCode != HttpURLConnection.HTTP_OK) throw IOException("The download server answered ${connection.responseCode}")
            target.outputStream().use { out ->
                connection.inputStream.use { input ->
                    val buffer = ByteArray(1 shl 16)
                    var done = 0L
                    var shown = 0
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        done += n
                        val percent = (done * 100 / apk.size).toInt().coerceAtMost(100)
                        if (percent != shown) show(UpdateState.Step.Downloading, percent / 100f)
                        shown = percent
                    }
                }
            }
        } finally {
            connection.disconnect()
        }
        if (target.length() != apk.size || !matches(target, apk)) {
            target.delete()
            throw IOException("The download is damaged")
        }
        return target
    }

    private fun matches(file: File, apk: Release.Apk): Boolean {
        val expected = apk.sha256 ?: return true
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) } == expected
    }

    /** Android checks that the file is signed with the same key as this app, and refuses it otherwise. */
    private fun install(file: File) {
        val installer = context.packageManager.packageInstaller
        installer.mySessions.forEach { runCatching { installer.abandonSession(it.sessionId) } }
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(file.length())
            // Pressing the button is enough. Android still asks where it insists on it.
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            session.openWrite("recorder.apk", 0, file.length()).use { out ->
                file.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            val result = Intent(context, UpdateReceiver::class.java).setAction(UpdateReceiver.ACTION_RESULT)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            prefs.edit().putBoolean("installing", true).commit() // The app may be closed any moment now.
            session.commit(PendingIntent.getBroadcast(context, 0, result, flags).intentSender)
        }
    }

    /** Android reports how the installation goes. After a success this app is already closed. */
    fun onResult(status: Int, detail: String?, confirm: Intent?) {
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION && confirm != null) {
            finish("Ready to install. Tap Update now if Android doesn't ask you.")
            _requests.trySend(UpdateRequest.Confirm(confirm))
            return
        }
        if (status == PackageInstaller.STATUS_SUCCESS) return
        // Starting over drops the previous session, which is no news.
        if (status == PackageInstaller.STATUS_FAILURE_ABORTED && _state.value.step != null && _state.value.step != UpdateState.Step.Installing) return
        Log.w(TAG, "Not installed: $status $detail")
        prefs.edit().remove("installing").apply()
        finish(
            when (status) {
                PackageInstaller.STATUS_FAILURE_ABORTED -> "The update wasn't installed"
                PackageInstaller.STATUS_FAILURE_STORAGE -> "There isn't enough free space for the update"
                PackageInstaller.STATUS_FAILURE_CONFLICT -> "The update is signed with a different key, so it can't replace this app"
                PackageInstaller.STATUS_FAILURE_BLOCKED -> "This phone blocked the update"
                else -> "Couldn't install the update"
            },
        )
    }

    /** Runs in the new version. Returns its number if the update was started from the app. */
    fun onReplaced(): String? {
        File(context.cacheDir, "update").deleteRecursively()
        val fromHere = prefs.getBoolean("installing", false)
        prefs.edit().remove("installing").apply()
        return installed.takeIf { fromHere }
    }

    private fun open(address: String) = (URL(address).openConnection() as HttpURLConnection).apply {
        connectTimeout = 20_000
        readTimeout = 30_000
    }

    private class NotReadyException(val version: Version) : IOException("$version has no APK yet")

    private companion object {
        const val TAG = "Updater"
        const val LATEST = "https://api.github.com/repos/rweilbacher/voice-recorder/releases/latest"
        const val OVERDUE_MS = 36 * 60 * 60 * 1000L
    }
}
