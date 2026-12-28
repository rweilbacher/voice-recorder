package dev.roland.recorder.audio

import android.content.Context
import android.os.Process
import android.util.Log
import dev.roland.recorder.data.Names
import dev.roland.recorder.data.RecordingStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.FileOutputStream
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/** A finished recording on its way into the library. [key] is the time it started, in milliseconds. */
data class Save(
    val key: Long,
    val name: String,
    val durationMs: Long,
    /** The library id, once it's saved. */
    val savedId: Long? = null,
)

/** Turns working files into library recordings without holding anything up. They can be renamed meanwhile. */
class BackgroundSaver(context: Context, private val store: RecordingStore) {
    val workDir = File(context.filesDir, "in-progress").apply { mkdirs() }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val oneAtATime = Mutex()
    private val _saves = MutableStateFlow<List<Save>>(emptyList())

    /** Everything saved since the app started, and everything still being saved. */
    val saves = _saves.asStateFlow()

    /** Adds the recording to [saves] at once and does the slow part in the background. */
    fun save(file: File, durationMs: Long, onDone: suspend (succeeded: Boolean) -> Unit) {
        val key = file.nameWithoutExtension.toLong()
        val started = LocalDateTime.ofInstant(Instant.ofEpochMilli(key), ZoneId.systemDefault())
        val name = nameFile(key).takeIf { it.exists() }?.readText()?.ifBlank { null } ?: Names.forTime(started)
        val taken = runCatching { store.names() }.getOrDefault(emptyList()) + _saves.value.filter { it.savedId == null }.map { it.name }
        _saves.update { list -> list.filter { it.key != key } + Save(key, Names.unique(name, taken), durationMs) }
        scope.launch {
            val succeeded = oneAtATime.withLock { finish(key, file) }
            onDone(succeeded)
        }
    }

    /** Renames a recording that is still being saved. Returns false if it's too late for that. */
    @Synchronized
    fun rename(key: Long, wanted: String): Boolean {
        val clean = Names.sanitize(wanted)
        require(clean.isNotEmpty()) { "The name is empty" }
        val save = _saves.value.firstOrNull { it.key == key } ?: return false
        if (save.savedId != null) return false
        nameFile(key).writeText(clean) // Kept on disk too, so the name survives if the app is killed now.
        _saves.update { list -> list.map { if (it.key == key) it.copy(name = clean) else it } }
        return true
    }

    fun isSaving(file: File) = _saves.value.any { it.savedId == null && "${it.key}" == file.nameWithoutExtension }

    private fun current(key: Long) = _saves.value.first { it.key == key }

    private fun finish(key: Long, file: File): Boolean {
        val priority = Process.getThreadPriority(Process.myTid())
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) // The screen goes first.
            var used = current(key).name
            val uri = store.save(used) { M4a.write(file, FileOutputStream(it)) }
            file.delete()
            val id = uri.lastPathSegment!!.toLong()
            while (true) {
                val wanted = markSaved(key, id, used) ?: break
                // Renamed after the file was created, so rename the file as well.
                try {
                    store.rename(store.get(id), wanted)
                } catch (e: Exception) {
                    Log.e(TAG, "Late rename failed", e)
                }
                used = wanted
            }
            return true
        } catch (e: Exception) {
            Log.e(TAG, "Saving failed", e)
            _saves.update { list -> list.filter { it.key != key } }
            return false
        } finally {
            Process.setThreadPriority(priority)
        }
    }

    /** Marks the save as finished, unless the wanted name has changed from [used]. Then returns the new name. */
    @Synchronized
    private fun markSaved(key: Long, id: Long, used: String): String? {
        val wanted = current(key).name
        if (wanted != used) return wanted
        nameFile(key).delete()
        _saves.update { list -> list.map { if (it.key == key) it.copy(savedId = id) else it } }
        return null
    }

    private fun nameFile(key: Long) = File(workDir, "$key.name")

    private companion object {
        const val TAG = "BackgroundSaver"
    }
}
