package app.openlisten

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.net.Uri
import android.provider.MediaStore
import app.openlisten.core.SplitNames
import app.openlisten.core.StreamRecorder
import java.io.File
import java.io.IOException
import java.time.Instant

data class SavedRecording(
    val uri: Uri,
    val name: String,
    val fileName: String,
    val startedAt: Instant,
    val durationMs: Long,
    val sizeBytes: Long,
)

/** [alias] is null for recordings made before each stream had its own folder. */
data class RecordingFolder(val alias: String?, val recordings: List<SavedRecording>)

/** The finished recordings in Music/OpenListen. Every call here blocks. */
class RecordingLibrary(private val resolver: ContentResolver) {
    private val collection =
        MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)

    /** Newest first, with the earlier recordings last. */
    fun load(): List<RecordingFolder> {
        val found = mutableListOf<Pair<String, SavedRecording>>()
        resolver.query(
            collection,
            arrayOf(
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.RELATIVE_PATH,
                MediaStore.MediaColumns.DATE_ADDED,
                MediaStore.MediaColumns.DURATION,
                MediaStore.MediaColumns.SIZE,
            ),
            "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?",
            arrayOf("$ROOT/%"),
            null,
        )?.use { row ->
            while (row.moveToNext()) {
                val fileName = row.getString(1).orEmpty()
                val parsed = StreamRecorder.parseFileName(fileName)
                found += row.getString(2).removePrefix("$ROOT/").trimEnd('/') to SavedRecording(
                    uri = ContentUris.withAppendedId(collection, row.getLong(0)),
                    name = parsed?.first ?: fileName,
                    fileName = fileName,
                    startedAt = parsed?.second ?: Instant.ofEpochSecond(row.getLong(3)),
                    durationMs = row.getLong(4),
                    sizeBytes = row.getLong(5),
                )
            }
        }
        return found.sortedByDescending { it.second.startedAt }
            .groupBy({ it.first }, { it.second })
            .map { (folder, recordings) ->
                val sorted = if (SplitNames.isSplitFolder(folder)) recordings.sortedBy { it.name } else recordings
                RecordingFolder(folder.ifEmpty { null }, sorted)
            }
            .sortedBy { it.alias == null }
    }

    fun delete(uri: Uri) {
        resolver.delete(uri, null, null)
    }

    /** Copies [file] into the shared folder [folder], or the top one if null. */
    @Throws(IOException::class)
    fun add(file: File, folder: String?, mimeType: String = "audio/mpeg") {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, listOfNotNull(ROOT, folder).joinToString("/"))
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values) ?: throw IOException("storage unavailable")
        try {
            val output = resolver.openOutputStream(uri) ?: throw IOException("storage unavailable")
            output.use { out -> file.inputStream().use { it.copyTo(out) } }
            val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            if (resolver.update(uri, done, null, null) != 1) throw IOException("storage unavailable")
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    }

    companion object {
        const val ROOT = "Music/OpenListen"
    }
}
