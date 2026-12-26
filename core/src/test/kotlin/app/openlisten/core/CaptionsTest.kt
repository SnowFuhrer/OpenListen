package app.openlisten.core

import com.sun.net.httpserver.HttpServer
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.security.MessageDigest
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CaptionsTest {
    private val temp = createTempDirectory().toFile()
    private val folder = File(temp, "model")
    private val body = ByteArray(300_000) { (it * 31 / 7).toByte() }
    private val ranges = mutableListOf<String?>()
    private var honourRange = true
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/big") { exchange ->
            val range = exchange.requestHeaders.getFirst("Range")
            ranges += range
            val from = range?.takeIf { honourRange }
                ?.removePrefix("bytes=")?.removeSuffix("-")?.toInt() ?: 0
            exchange.sendResponseHeaders(if (from > 0) 206 else 200, (body.size - from).toLong())
            // The client may hang up early.
            runCatching { exchange.responseBody.use { it.write(body, from, body.size - from) } }
        }
        start()
    }

    @AfterTest
    fun tearDown() {
        server.stop(0)
        temp.deleteRecursively()
    }

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it) }

    private fun download(hash: String = sha256(body), path: String = "/big") = FileSetDownload(
        folder,
        listOf(
            RemoteFile(
                "big", "http://127.0.0.1:${server.address.port}$path", body.size.toLong(), hash,
            ),
        ),
    )

    @Test
    fun `downloads and checks the files`() {
        val download = download()
        assertFalse(download.isComplete)
        var last = 0L
        assertTrue(download.run { last = it; true })
        assertEquals(body.size.toLong(), last)
        assertTrue(download.isComplete)
        assertContentEquals(body, File(folder, "big").readBytes())
        download.delete()
        assertFalse(download.isComplete)
    }

    @Test
    fun `a stopped download carries on where it stopped`() {
        assertFalse(download().run { it < 100_000 })
        assertFalse(folder.exists())
        assertTrue(download().run { true })
        assertTrue(ranges.last()!!.removePrefix("bytes=").removeSuffix("-").toInt() >= 100_000)
        assertContentEquals(body, File(folder, "big").readBytes())
    }

    @Test
    fun `starts again if the server ignores the range`() {
        assertFalse(download().run { it < 100_000 })
        honourRange = false
        assertTrue(download().run { true })
        assertContentEquals(body, File(folder, "big").readBytes())
    }

    @Test
    fun `refuses a file that does not match its checksum`() {
        assertFailsWith<IOException> { download(hash = "0".repeat(64)).run { true } }
        assertFalse(folder.exists())
        assertTrue(download().run { true })
    }

    @Test
    fun `reports a missing file`() {
        assertFailsWith<IOException> { download(path = "/none").run { true } }
        assertFalse(folder.exists())
    }

    @Test
    fun `joins segments that split a word`() {
        val transcript = Transcript()
        assertEquals("the posit", transcript.with(" the posit"))
        transcript.settle(" the posit")
        assertEquals("the position of", transcript.with("ion of"))
    }

    @Test
    fun `marks a jump in the audio`() {
        val transcript = Transcript()
        transcript.gap()
        transcript.settle(" In the begin")
        transcript.gap()
        assertEquals("In the begin … and", transcript.with("and"))
    }

    @Test
    fun `keeps only the latest whole words`() {
        val transcript = Transcript(maxLength = 12)
        transcript.settle(" one two three four")
        assertEquals("three four", transcript.with(""))
        assertEquals("four five", transcript.with(" five"))
    }
}
