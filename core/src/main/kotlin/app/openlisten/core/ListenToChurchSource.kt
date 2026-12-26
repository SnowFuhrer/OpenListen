package app.openlisten.core

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Uses the same public requests as the listentochurch.com web page.
 * They are undocumented and may change without notice.
 */
class ListenToChurchSource(
    private val siteBase: String = "https://listentochurch.com",
    private val userAgent: String = USER_AGENT,
    private val timeoutMs: Int = 10_000,
    private val audioUrls: Regex = AUDIO_URL,
) : StreamSource {

    override fun search(query: String): SearchResult = try {
        val q = URLEncoder.encode(query.trim(), "UTF-8")
        val results = getJson("/api/v1/public/streams/search?q=$q&limit=10")["results"]
        SearchResult.Hits(
            (results as? JsonArray).orEmpty().filterIsInstance<JsonObject>().mapNotNull { item ->
                val alias = item.text("alias") ?: return@mapNotNull null
                SearchHit(alias, item.text("name") ?: alias, item.text("location"))
            },
        )
    } catch (e: IOException) {
        SearchResult.Failed(describe(e))
    }

    override fun lookup(input: String): Lookup {
        val requested = parseAlias(input) ?: return Lookup.NotFound
        return try {
            val status = getStatus(requested)
            if (!status.isFound()) return Lookup.NotFound
            val alias = status.text("alias")?.let(::parseAlias) ?: requested
            val page = get("/listen/$alias")
            Lookup.Found(
                Stream(
                    alias = alias,
                    name = parseName(page) ?: alias,
                    isLive = status.text("message") == ONLINE,
                    note = status.text("motd")?.let(::plainText),
                    audioUrl = AUDIO_URL.findAll(page).map { it.value }.toList()
                        // Prefer the plain address the page gives for external players.
                        .let { urls -> urls.find { it.startsWith("http:") } ?: urls.firstOrNull() },
                ),
            )
        } catch (e: IOException) {
            Lookup.Failed(describe(e))
        }
    }

    override fun status(alias: String): StreamStatus {
        val valid = parseAlias(alias) ?: return StreamStatus.Offline("Stream not found")
        return try {
            val status = getStatus(valid)
            val message = status.text("message")
            when {
                !status.isFound() -> StreamStatus.Offline("Stream not found")
                message == null -> StreamStatus.Unknown("Unexpected response")
                message == ONLINE -> StreamStatus.Online
                else -> StreamStatus.Offline(message)
            }
        } catch (e: IOException) {
            StreamStatus.Unknown(describe(e))
        }
    }

    override fun isAudioUrl(url: String) = audioUrls.matches(url)

    override fun openAudio(url: String): AudioConnection = try {
        connectAudio(url)
    } catch (e: IOException) {
        throw ConnectionLost(e)
    }

    private fun connectAudio(url: String): AudioConnection {
        var target = url
        repeat(MAX_REDIRECTS + 1) {
            if (!isAudioUrl(target)) throw IOException("Not an audio address on this site")
            val connection = connect(target)
            var keep = false
            try {
                // Follow redirects by hand, so that each address gets checked.
                connection.instanceFollowRedirects = false
                connection.setRequestProperty("Accept-Encoding", "identity")
                val code = connection.responseCode
                if (code in 300..399) {
                    val location = connection.getHeaderField("Location")
                        ?: throw IOException("HTTP $code")
                    target = URL(URL(target), location).toString()
                    return@repeat
                }
                if (code != 200) throw IOException("HTTP $code")
                val type = connection.contentType.orEmpty()
                if (!type.startsWith("audio/", ignoreCase = true)) {
                    throw IOException("The server sent \"$type\" instead of audio")
                }
                keep = true
                return HttpAudio(connection)
            } finally {
                if (!keep) connection.disconnect()
            }
        }
        throw IOException("Too many redirects")
    }

    private class HttpAudio(private val connection: HttpURLConnection) : AudioConnection {
        private val input = connection.inputStream

        override fun read(buffer: ByteArray): Int = try {
            input.read(buffer)
        } catch (e: IOException) {
            throw ConnectionLost(e)
        }

        override fun close() = connection.disconnect()
    }

    private fun getStatus(alias: String): JsonObject {
        val status = getJson("/api/v1/public/stream/status/$alias")
        if (status["found"] == null) throw IOException("Unexpected response")
        return status
    }

    private fun JsonObject.isFound() = text("found") == "1"

    private fun getJson(path: String): JsonObject {
        val body = get(path)
        return try {
            Json.parseToJsonElement(body) as? JsonObject
        } catch (e: SerializationException) {
            null
        } ?: throw IOException("Unexpected response")
    }

    private fun get(path: String): String {
        val connection = connect(siteBase + path)
        try {
            val code = connection.responseCode
            if (code == 429) throw IOException("Too many requests. Wait a moment and try again.")
            if (code != 200) throw IOException("HTTP $code")
            return connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    private fun connect(url: String): HttpURLConnection {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = timeoutMs
        connection.readTimeout = timeoutMs
        connection.setRequestProperty("User-Agent", userAgent)
        return connection
    }

    private fun describe(e: IOException) = e.message ?: e.javaClass.simpleName

    companion object {
        const val USER_AGENT = "OpenListen/0.3"
        private const val MAX_REDIRECTS = 5
        private const val ONLINE = "Stream is Online"
        private const val ALIAS = "[A-Za-z0-9_-][A-Za-z0-9._-]{0,99}"
        private val ALIAS_ONLY = Regex(ALIAS)
        private val LISTEN_LINK = Regex(
            "(?:https?://)?(?:www\\.)?listentochurch\\.com/listen/($ALIAS)/?(?:[?#].*)?",
            RegexOption.IGNORE_CASE,
        )
        private val AUDIO_URL =
            Regex("https?://[a-z0-9-]+\\.listentochurch\\.com:\\d+/[A-Za-z0-9_-]+\\.mp3")

        // The page embeds the display name as a JSON string.
        private val NAME = Regex("var shareTitle = (\"(?:[^\"\\\\]|\\\\.)*\")")

        internal fun parseAlias(input: String): String? {
            val text = input.trim()
            return LISTEN_LINK.matchEntire(text)?.groupValues?.get(1)
                ?: text.takeIf { ALIAS_ONLY.matches(it) }
        }

        internal fun parseName(page: String): String? = try {
            NAME.find(page)?.groupValues?.get(1)
                ?.let { (Json.parseToJsonElement(it) as? JsonPrimitive)?.contentOrNull }
                ?.trim()?.ifEmpty { null }
        } catch (e: SerializationException) {
            null
        }

        private fun JsonObject.text(key: String): String? =
            (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.ifEmpty { null }
    }
}
