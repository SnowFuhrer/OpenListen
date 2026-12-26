package app.openlisten.core

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Looks for a newer release of this app on GitHub. */
class UpdateCheck(
    /** The end of the file name to offer, such as ".apk". One release can hold several files. */
    private val fileSuffix: String,
    private val latestReleaseUrl: String = LATEST_RELEASE,
    private val timeoutMs: Int = 10_000,
) {
    sealed interface Result {
        data object UpToDate : Result
        data class Available(val version: String, val downloadUrl: String) : Result
        data class Failed(val reason: String) : Result
    }

    /** Blocks on the network and never throws. */
    fun run(currentVersion: String): Result = try {
        val release = latestRelease()
        val version = release.text("tag_name")?.removePrefix("v")
            ?: throw IOException("Unexpected response")
        val file = (release["assets"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
            .find { it.text("name").orEmpty().endsWith(fileSuffix) }
            ?.text("browser_download_url")
        // A release without a file for this system has nothing to offer.
        if (file != null && isNewer(version, currentVersion)) Result.Available(version, file)
        else Result.UpToDate
    } catch (e: IOException) {
        Result.Failed(e.message ?: e.javaClass.simpleName)
    }

    private fun latestRelease(): JsonObject {
        val connection = URL(latestReleaseUrl).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = timeoutMs
            connection.readTimeout = timeoutMs
            connection.setRequestProperty("User-Agent", "OpenListen")
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            val code = connection.responseCode
            if (code != 200) throw IOException("HTTP $code")
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            return Json.parseToJsonElement(body) as? JsonObject
                ?: throw IOException("Unexpected response")
        } catch (e: SerializationException) {
            throw IOException("Unexpected response", e)
        } finally {
            connection.disconnect()
        }
    }

    private fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull

    companion object {
        private const val LATEST_RELEASE =
            "https://api.github.com/repos/SnowFuhrer/OpenListen/releases/latest"

        /** Compares numbers, so 0.10 is newer than 0.9. */
        internal fun isNewer(version: String, than: String): Boolean {
            val new = numbers(version)
            val old = numbers(than)
            for (i in 0 until maxOf(new.size, old.size)) {
                val difference = new.getOrElse(i) { 0 }.compareTo(old.getOrElse(i) { 0 })
                if (difference != 0) return difference > 0
            }
            return false
        }

        private fun numbers(version: String): List<Int> =
            version.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
    }
}
