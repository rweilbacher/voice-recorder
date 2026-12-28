package dev.roland.recorder.data

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import java.io.FileDescriptor
import java.io.IOException

data class Recording(
    val id: Long,
    val uri: Uri,
    val name: String,
    val durationMs: Long,
    val sizeBytes: Long,
    val createdAt: Long,
    /** Still being written. Such a recording has a temporary negative id and can only be renamed. */
    val saving: Boolean = false,
    /** The temporary id it had while it was being saved, if that happened since the app started. */
    val temporaryId: Long? = null,
) {
    fun hasId(other: Long?) = other != null && (id == other || temporaryId == other)
}

/** Recordings are ordinary files in the phone's Recordings/Recorder folder. */
class RecordingStore(private val context: Context) {
    private val resolver = context.contentResolver
    private val collection = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    val folder: String =
        (if (Build.VERSION.SDK_INT >= 31) Environment.DIRECTORY_RECORDINGS else Environment.DIRECTORY_MUSIC) + "/Recorder/"
    val mimeType: String = MimeTypeMap.getSingleton().getMimeTypeFromExtension("m4a") ?: "audio/mp4"

    fun list(): List<Recording> = query(null)

    fun get(id: Long): Recording = query(id).firstOrNull() ?: throw IOException("The recording is no longer there")

    fun names(): List<String> = buildList {
        resolver.query(collection, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), VISIBLE, arrayOf(folder), null)?.use { c ->
            while (c.moveToNext()) add(c.getString(0).orEmpty().removeSuffix(EXT))
        }
    }

    private fun query(id: Long?): List<Recording> {
        val columns = arrayOf(
            MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.DURATION,
            MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_ADDED,
        )
        val result = ArrayList<Recording>()
        resolver.query(
            collection, columns, if (id == null) VISIBLE else "$VISIBLE AND ${MediaStore.MediaColumns._ID} = $id", arrayOf(folder),
            "${MediaStore.MediaColumns.DATE_ADDED} DESC, ${MediaStore.MediaColumns._ID} DESC",
        )?.use { c ->
            while (c.moveToNext()) {
                val uri = ContentUris.withAppendedId(collection, c.getLong(0))
                result += Recording(
                    id = c.getLong(0), uri = uri,
                    name = (c.getString(1) ?: "Recording").removeSuffix(EXT),
                    durationMs = c.getLong(2).takeIf { it > 0 } ?: readDuration(uri),
                    sizeBytes = c.getLong(3), createdAt = c.getLong(4),
                )
            }
        }
        return result
    }

    /** Creates a file, lets [write] fill it, and only then makes it visible. */
    fun save(name: String, write: (FileDescriptor) -> Unit): Uri {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, Names.unique(name, names()) + EXT)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values) ?: throw IOException("Could not create the file")
        try {
            (resolver.openFileDescriptor(uri, "rw") ?: throw IOException("Could not open the file")).use { write(it.fileDescriptor) }
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
        return uri
    }

    /** Renames the file and returns the name it ended up with. */
    fun rename(recording: Recording, wanted: String): String {
        val clean = Names.sanitize(wanted)
        require(clean.isNotEmpty()) { "The name is empty" }
        if (clean == recording.name) return clean
        val taken = list().filter { it.id != recording.id }.mapTo(ArrayList()) { it.name }
        // A file this app can't see (from an earlier install) may still hold the name, so retry a few times.
        repeat(20) {
            val candidate = Names.unique(clean, taken)
            val values = ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, candidate + EXT) }
            try {
                if (resolver.update(recording.uri, values, null, null) == 0) throw IOException("The recording is no longer there")
                // Android may quietly pick another name, such as "Band (1) (1)". Then try the next number instead.
                if (get(recording.id).name == candidate) return candidate
                taken += candidate
            } catch (e: IllegalStateException) {
                taken += candidate
            } catch (e: android.database.sqlite.SQLiteConstraintException) {
                taken += candidate
            }
        }
        throw IOException("Could not rename the recording")
    }

    fun delete(recording: Recording) {
        resolver.delete(recording.uri, null, null)
    }

    private fun readDuration(uri: Uri): Long = runCatching {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0
        } finally {
            retriever.release()
        }
    }.getOrDefault(0)

    companion object {
        const val EXT = ".m4a"
        private const val VISIBLE = "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND ${MediaStore.MediaColumns.IS_PENDING} = 0"
    }
}
