package app.openlisten.core

import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CoreTest {
    private val dir: File = Files.createTempDirectory("rec").toFile()
    private val clock = { Instant.parse("2026-12-25T17:00:00Z") }

    @Test
    fun recordsAcrossReconnectsIntoOneFile() {
        val recorder = StreamRecorder(dir, clock)
        recorder.write(byteArrayOf(9), 0, 1) // not recording yet, so ignored
        recorder.start("St. Paul's / Main")
        recorder.write(byteArrayOf(0, 1, 2, 3), 1, 2)
        recorder.write(byteArrayOf(4), 0, 1)
        val file = recorder.stop()!!
        assertEquals("St__Paul_s___Main_20261225_170000.mp3", file.name)
        assertContentEquals(byteArrayOf(1, 2, 4), file.readBytes())
        assertFalse(recorder.isRecording)
    }

    @Test
    fun neverOverwritesAnEarlierRecording() {
        val recorder = StreamRecorder(dir, clock)
        repeat(2) {
            recorder.start("a")
            recorder.write(byteArrayOf(1), 0, 1)
            recorder.stop()
        }
        assertEquals(2, recorder.finishedFiles().size)
    }

    @Test
    fun emptyRecordingLeavesNothingBehind() {
        val recorder = StreamRecorder(dir, clock)
        recorder.start("a")
        assertNull(recorder.stop())
        assertEquals(0, dir.listFiles()!!.size)
    }

    @Test
    fun recoversAfterACrash() {
        File(dir, "a.mp3.part").writeBytes(byteArrayOf(1))
        File(dir, "b.mp3.part").writeBytes(byteArrayOf())
        assertEquals(listOf("a.mp3"), StreamRecorder(dir).recover().map { it.name })
        assertEquals(1, dir.listFiles()!!.size)
    }

    @Test
    fun givesUpOnlyAfterTheWholeGracePeriod() {
        val policy = ReconnectPolicy()
        val offline = StreamStatus.Offline("off")
        assertIs<ReconnectPolicy.Decision.RetryIn>(policy.onDropped(offline, 0))
        assertIs<ReconnectPolicy.Decision.RetryIn>(policy.onDropped(offline, 139_999))
        assertEquals(ReconnectPolicy.Decision.GiveUp, policy.onDropped(offline, 140_000))
    }

    @Test
    fun failedCheckResetsTheGracePeriod() {
        val policy = ReconnectPolicy()
        val offline = StreamStatus.Offline("off")
        policy.onDropped(offline, 0)
        policy.onDropped(StreamStatus.Unknown("no network"), 100_000)
        assertIs<ReconnectPolicy.Decision.RetryIn>(policy.onDropped(offline, 200_000))
        assertEquals(ReconnectPolicy.Decision.GiveUp, policy.onDropped(offline, 340_000))
    }

    @Test
    fun backsOffThenStartsOverOnceHealthy() {
        val policy = ReconnectPolicy()
        val delays = List(7) {
            (policy.onDropped(StreamStatus.Online, 0) as ReconnectPolicy.Decision.RetryIn).delayMs
        }
        assertEquals(listOf(1_000L, 2_000, 4_000, 8_000, 16_000, 30_000, 30_000), delays)
        assertEquals(
            ReconnectPolicy.Decision.GiveUp,
            policy.onDropped(StreamStatus.Online, 30 * 60_000),
        )
        policy.onHealthy()
        assertEquals(
            ReconnectPolicy.Decision.RetryIn(1_000),
            policy.onDropped(StreamStatus.Online, 31 * 60_000),
        )
    }

    /** Responses copied (shortened) from the real site. */
    private fun withSite(block: (ListenToChurchSource) -> Unit) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            val path = exchange.requestURI.path
            val query = exchange.requestURI.rawQuery.orEmpty()
            val found = """{"full":0,"found":1,"alias":"northernlights",""" +
                """"motd":"Sunday Morning service 10:45","message":"%s"}"""
            val page = """<audio><source src="https://us-az-phoenix-17.listentochurch.com:8443/2665898.mp3">
                <p>URL: <b>http://us-az-phoenix-17.listentochurch.com:8000/2665898.mp3</b></p>
                var shareTitle = "Northern \"Lights\" Cong., Silver Valley, AB& more";"""
            val body = when (path) {
                "/api/v1/public/stream/status/northernlights",
                "/api/v1/public/stream/status/2665898" -> found.format("Stream is Offline")
                "/api/v1/public/stream/status/live" -> found.format("Stream is Online")
                "/api/v1/public/stream/status/locked" ->
                    """{"found":1,"alias":"locked","message":"Stream is Online"}"""
                "/api/v1/public/stream/status/missing" -> """{"found":0}"""
                "/api/v1/public/stream/status/markup" ->
                    """{"found":1,"message":"Stream is Offline","motd":"<p>One<\/p><p>&amp; two<\/p>"}"""
                "/listen/northernlights" -> page
                "/listen/locked" -> "<html>Sign in</html>"
                "/api/v1/public/streams/search" ->
                    if (query == "q=silver+valley&limit=10") {
                        """{"results":[{"alias":"coonvalley","alias2":null,"name":"Coon Valley",""" +
                            """"location":"Coon Valley, WI"},{"alias":"bare","name":null}]}"""
                    } else """{"results":[]}"""
                else -> "<html>"
            }.toByteArray()
            val code = if (path.endsWith("/limited")) 429 else 200
            exchange.sendResponseHeaders(code, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            block(ListenToChurchSource(siteBase = "http://127.0.0.1:${server.address.port}"))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun looksUpByAliasNumberOrLink() = withSite { source ->
        val expected = Lookup.Found(
            Stream(
                alias = "northernlights",
                name = "Northern \"Lights\" Cong., Silver Valley, AB& more",
                isLive = false,
                note = "Sunday Morning service 10:45",
                audioUrl = "http://us-az-phoenix-17.listentochurch.com:8000/2665898.mp3",
            ),
        )
        assertEquals<Lookup>(expected, source.lookup(" northernlights "))
        assertEquals<Lookup>(expected, source.lookup("2665898"))
        assertEquals<Lookup>(
            expected,
            source.lookup("https://listentochurch.com/listen/northernlights"),
        )
        assertEquals<Lookup>(Lookup.NotFound, source.lookup("missing"))
        assertEquals<Lookup>(Lookup.NotFound, source.lookup("../admin?x=1"))
    }

    @Test
    fun lockedStreamHasNoAudioUrl() = withSite { source ->
        assertNull((source.lookup("locked") as Lookup.Found).stream.audioUrl)
    }

    @Test
    fun descriptionMarkupBecomesPlainText() = withSite { source ->
        assertEquals("One\n& two", (source.lookup("markup") as Lookup.Found).stream.note)
    }

    @Test
    fun searchesByName() = withSite { source ->
        assertEquals<SearchResult>(
            SearchResult.Hits(
                listOf(
                    SearchHit("coonvalley", "Coon Valley", "Coon Valley, WI"),
                    SearchHit("bare", "bare", null),
                ),
            ),
            source.search("silver valley"),
        )
        assertEquals<SearchResult>(SearchResult.Hits(emptyList()), source.search("zzz"))
    }

    @Test
    fun readsStatus() = withSite { source ->
        assertEquals<StreamStatus>(StreamStatus.Online, source.status("live"))
        assertEquals<StreamStatus>(
            StreamStatus.Offline("Stream is Offline"),
            source.status("northernlights"),
        )
        assertIs<StreamStatus.Unknown>(source.status("limited"))
        assertIs<StreamStatus.Unknown>(source.status("garbage"))
        assertIs<Lookup.Failed>(source.lookup("garbage"))
    }

    @Test
    fun networkFailureIsNotReportedAsOffline() {
        val source = ListenToChurchSource(siteBase = "http://127.0.0.1:1")
        assertIs<StreamStatus.Unknown>(source.status("a"))
        assertIs<Lookup.Failed>(source.lookup("a"))
        assertIs<SearchResult.Failed>(source.search("abc"))
    }

    @Test
    fun onlyAcceptsAudioFromTheSite() {
        val source = ListenToChurchSource()
        assertTrue(source.isAudioUrl("http://us-az-phoenix-17.listentochurch.com:8000/2665898.mp3"))
        assertFalse(source.isAudioUrl("http://evil.example/a.mp3"))
        assertFalse(source.isAudioUrl("http://evil.example/?x.listentochurch.com:8000/1.mp3"))
    }
}
