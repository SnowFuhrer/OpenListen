package app.openlisten.core

import app.openlisten.core.UpdateCheck.Result
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class UpdateCheckTest {
    private var code = 200
    private var body = """{"tag_name":"v0.5","assets":[
        {"name":"openlisten_0.5_amd64.deb","browser_download_url":"https://example.com/deb"},
        {"name":"OpenListen-0.5.apk","browser_download_url":"https://example.com/apk"}]}"""
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/latest") { exchange ->
            val bytes = body.toByteArray()
            exchange.sendResponseHeaders(code, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        start()
    }

    @AfterTest
    fun tearDown() = server.stop(0)

    private fun check(current: String, suffix: String = ".apk") =
        UpdateCheck(suffix, "http://127.0.0.1:${server.address.port}/latest").run(current)

    @Test
    fun `offers the file for this system`() {
        assertEquals(Result.Available("0.5", "https://example.com/apk"), check("0.4"))
        assertEquals(Result.Available("0.5", "https://example.com/deb"), check("0.4", ".deb"))
    }

    @Test
    fun `offers nothing without a newer version or a matching file`() {
        assertEquals(Result.UpToDate, check("0.5"))
        assertEquals(Result.UpToDate, check("0.6"))
        assertEquals(Result.UpToDate, check("0.4", ".exe"))
    }

    @Test
    fun `reports failures instead of throwing`() {
        body = "<html>"
        assertIs<Result.Failed>(check("0.4"))
        body = "{}"
        assertIs<Result.Failed>(check("0.4"))
        code = 403
        assertEquals(Result.Failed("HTTP 403"), check("0.4"))
        server.stop(0)
        assertIs<Result.Failed>(check("0.4"))
    }

    @Test
    fun `compares versions by number`() {
        assertTrue(UpdateCheck.isNewer("0.10", "0.9"))
        assertTrue(UpdateCheck.isNewer("1.0", "0.9.9"))
        assertTrue(UpdateCheck.isNewer("0.4.1", "0.4"))
        assertFalse(UpdateCheck.isNewer("0.4", "0.4.0"))
        assertFalse(UpdateCheck.isNewer("0.4", "0.10"))
    }
}
