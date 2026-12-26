package app.openlisten.core

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

class RemoteFile(val name: String, val url: String, val size: Long, val sha256: String)

/**
 * Downloads files that are only useful together into [folder], which only exists once
 * every file has arrived and matched its checksum. An interrupted download carries on
 * where it stopped. Everything here blocks.
 */
class FileSetDownload(
    private val folder: File,
    private val files: List<RemoteFile>,
    private val timeoutMs: Int = 15_000,
) {
    private val partial = File(folder.path + ".part")

    val totalBytes = files.sumOf { it.size }

    val isComplete: Boolean
        get() = files.all { File(folder, it.name).length() == it.size }

    /** [onProgress] gets the bytes so far. Stops early, keeping them, if it returns false. */
    @Throws(IOException::class)
    fun run(onProgress: (Long) -> Boolean): Boolean {
        if (isComplete) return true
        if (!partial.isDirectory && !partial.mkdirs()) throw IOException("storage unavailable")
        var before = 0L
        for (file in files) {
            if (!fetch(file, File(partial, file.name)) { onProgress(before + it) }) return false
            before += file.size
        }
        folder.deleteRecursively()
        if (!partial.renameTo(folder)) throw IOException("storage unavailable")
        return true
    }

    fun delete() {
        folder.deleteRecursively()
        partial.deleteRecursively()
    }

    private fun fetch(file: RemoteFile, target: File, onProgress: (Long) -> Boolean): Boolean {
        if (target.length() > file.size) target.delete()
        if (target.length() < file.size && !transfer(file, target, onProgress)) return false
        if (target.length() != file.size) throw IOException("the connection was lost")
        if (sha256(target) != file.sha256) {
            target.delete()
            throw IOException("${file.name} arrived damaged")
        }
        return onProgress(file.size)
    }

    private fun transfer(file: RemoteFile, target: File, onProgress: (Long) -> Boolean): Boolean {
        val connection = URL(file.url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = timeoutMs
            connection.readTimeout = timeoutMs
            connection.setRequestProperty("Accept-Encoding", "identity")
            val existing = target.length()
            if (existing > 0) connection.setRequestProperty("Range", "bytes=$existing-")
            val code = connection.responseCode
            if (code != 200 && code != 206) throw IOException("HTTP $code")

            // A server that ignores the range sends the whole file again.
            val resumed = code == 206
            var bytes = if (resumed) existing else 0
            FileOutputStream(target, resumed).use { output ->
                val buffer = ByteArray(64 * 1024)
                val input = connection.inputStream
                while (bytes <= file.size) {
                    if (!onProgress(bytes)) return false
                    val count = input.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                    bytes += count
                }
            }
            return true
        } finally {
            connection.disconnect()
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
