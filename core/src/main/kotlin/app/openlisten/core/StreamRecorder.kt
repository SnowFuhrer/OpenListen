package app.openlisten.core

import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

/**
 * Writes one recording at a time into [dir]. MP3 needs no container, so no FFmpeg is
 * involved, and audio from a new connection can simply be added to the end.
 *
 * The file ends in ".part" until finished. Not thread-safe.
 */
class StreamRecorder(
    private val dir: File,
    private val now: () -> Instant = Instant::now,
    private val openFile: (File) -> OutputStream = { it.outputStream() },
) {
    private var out: OutputStream? = null
    private var part: File? = null

    val isRecording: Boolean get() = out != null

    @Throws(IOException::class)
    fun start(name: String) {
        if (out != null) return
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Cannot create $dir")
        val base = "${sanitizeFileName(name)}_${TIMESTAMP.format(now())}"
        val file = generateSequence(0) { it + 1 }
            .map { File(dir, (if (it == 0) base else "${base}_$it") + ".mp3$PART") }
            .first { !it.exists() && !finished(it).exists() }
        out = openFile(file)
        part = file
    }

    @Throws(IOException::class)
    fun write(buffer: ByteArray, offset: Int, length: Int) {
        out?.write(buffer, offset, length)
    }

    /** Returns the finished file, or null if nothing was recorded. */
    fun stop(): File? {
        val stream = out ?: return null
        val file = part!!
        out = null
        part = null
        try {
            stream.close()
        } catch (_: IOException) {
            // Whatever reached the disk is still playable, so keep it.
        }
        return finish(file)
    }

    /** Finishes files left behind if the app was killed. Call before anything records here. */
    fun recover(): List<File> =
        dir.listFiles { f -> f.name.endsWith(PART) && f != part }.orEmpty().mapNotNull(::finish)

    /** Finished files still waiting to be exported. */
    fun finishedFiles(): List<File> =
        dir.listFiles { f -> f.name.endsWith(".mp3") }.orEmpty().sortedBy { it.name }

    private fun finish(file: File): File? {
        if (file.length() == 0L) {
            file.delete()
            return null
        }
        val target = finished(file)
        return if (file.renameTo(target)) target else file
    }

    private fun finished(part: File) = File(part.path.removeSuffix(PART))

    companion object {
        private const val PART = ".part"
        private val TIMESTAMP =
            DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss").withZone(ZoneOffset.UTC)
        private val FILE_NAME = Regex("(.+)_(\\d{8}_\\d{6})(?:_\\d+)?(?: \\(\\d+\\))?\\.mp3")

        fun sanitizeFileName(name: String): String =
            name.map { if (it.isLetterOrDigit() || it == '-' || it == '_') it else '_' }
                .joinToString("").trim('_').take(80).ifEmpty { "recording" }

        /** The folder for a stream's recordings. Never empty, hidden or a parent path. */
        fun folderName(alias: String): String =
            alias.map { if (it.isLetterOrDigit() || it in "-_.") it else '_' }
                .joinToString("").trim('.').take(100).ifEmpty { "recording" }

        /** Reads the stream name and start time back out of a file name made by [start]. */
        fun parseFileName(fileName: String): Pair<String, Instant>? {
            val (name, time) = FILE_NAME.matchEntire(fileName)?.destructured ?: return null
            return try {
                name.replace('_', ' ') to TIMESTAMP.parse(time, Instant::from)
            } catch (_: DateTimeParseException) {
                null
            }
        }
    }
}
