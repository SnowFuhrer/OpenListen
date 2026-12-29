package app.openlisten.core

import com.sun.net.httpserver.HttpServer
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.nio.file.Files
import java.time.Instant
import java.util.concurrent.CompletableFuture
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LiveRecordingTest {
    private companion object {
        const val TWO_HOURS = 2 * 60 * 60_000L
    }

    private val root: File = Files.createTempDirectory("live").toFile()

    /** A pretend site. Each connection to an address is served by the next entry in [audio]. */
    private class FakeSource(
        var status: () -> StreamStatus = { StreamStatus.Online },
        val audio: (url: String) -> AudioConnection,
    ) : StreamSource {
        val opened = mutableListOf<String>()

        override fun search(query: String) = SearchResult.Hits(emptyList())
        override fun lookup(input: String): Lookup =
            Lookup.Found(Stream(input, input, true, null, "$input-new-address"))
        override fun status(alias: String) = status()
        override fun isAudioUrl(url: String) = true
        override fun openAudio(url: String): AudioConnection {
            opened += url
            return audio(url)
        }
    }

    /** Sends each chunk, then ends the connection. */
    private fun chunks(vararg data: Int, onRead: () -> Unit = {}) = object : AudioConnection {
        val left = ArrayDeque(data.toList())
        override fun read(buffer: ByteArray): Int {
            onRead()
            buffer[0] = (left.removeFirstOrNull() ?: return -1).toByte()
            return 1
        }
        override fun close() = Unit
    }

    /** Stays open and sends only what the test gives it, until closed. */
    private class Manual : AudioConnection {
        val queue = LinkedBlockingQueue<Int>()
        override fun read(buffer: ByteArray): Int {
            val next = queue.take()
            if (next < 0) throw ConnectionLost(IOException("closed"))
            buffer[0] = next.toByte()
            return 1
        }
        override fun close() = queue.put(-1)
    }

    private fun lost(): Nothing = throw ConnectionLost(IOException("no route"))

    private fun recorder(alias: String) =
        StreamRecorder(File(root, StreamRecorder.folderName(alias)), { Instant.EPOCH })

    private fun LiveRecording.runInBackground() =
        CompletableFuture.supplyAsync { run("name") }

    private fun <T> CompletableFuture<T>.await(): T = get(5, TimeUnit.SECONDS)

    private fun waitUntil(condition: () -> Boolean) {
        val end = System.nanoTime() + 5_000_000_000
        while (!condition()) {
            assertTrue(System.nanoTime() < end, "timed out")
            Thread.sleep(2)
        }
    }

    @Test
    fun recordsTwoStreamsSeparatelyAndStoppingOneLeavesTheOther() {
        val connections = mapOf("a" to Manual(), "b" to Manual())
        val source = FakeSource { connections.getValue(it) }
        val a = LiveRecording(source, "a", "a", recorder("a"))
        val b = LiveRecording(source, "b", "b", recorder("b"))
        val resultA = a.runInBackground()
        val resultB = b.runInBackground()

        connections.getValue("a").queue.put(1)
        connections.getValue("b").queue.put(7)
        waitUntil { a.bytes == 1L && b.bytes == 1L }
        a.stop()
        val fileA = resultA.await().files.single()
        assertEquals(LiveRecording.End.Stopped, resultA.await().end)

        connections.getValue("b").queue.put(8)
        waitUntil { b.bytes == 2L }
        assertEquals(LiveRecording.State.RECORDING, b.state)
        b.stop()
        val fileB = resultB.await().files.single()

        assertContentEquals(byteArrayOf(1), fileA.readBytes())
        assertContentEquals(byteArrayOf(7, 8), fileB.readBytes())
        assertEquals("a" to "b", fileA.parentFile.name to fileB.parentFile.name)
    }

    @Test
    fun reconnectsIntoTheSameFileAndEndsOnceOfflineLongEnough() {
        var now = 0L
        val connections = ArrayDeque(listOf(chunks(1, 2), chunks(3)))
        val source = FakeSource { connections.removeFirstOrNull() ?: lost() }
        source.status = {
            if (connections.isEmpty()) StreamStatus.Offline("off") else StreamStatus.Online
        }
        val result = LiveRecording(
            source, "a", "a", recorder("a"), clock = { now }, sleep = { now += it },
        ).run("name")

        assertEquals(LiveRecording.End.StreamEnded, result.end)
        assertContentEquals(byteArrayOf(1, 2, 3), result.files.single().readBytes())
        assertEquals(1, File(root, "a").listFiles()!!.size)
        assertTrue(now - TWO_HOURS in 140_000..210_000, "ended after $now ms")
    }

    @Test
    fun endsWhenOfflineEvenIfTheServerKeepsSendingSilence() {
        var now = 0L
        val endless = object : AudioConnection {
            override fun read(buffer: ByteArray): Int {
                now += 1_000
                return 1
            }
            override fun close() = Unit
        }
        val source = FakeSource { endless }
        source.status = {
            if (now < 600_000) StreamStatus.Online else StreamStatus.Offline("off")
        }
        val result = LiveRecording(
            source, "a", "a", recorder("a"), clock = { now }, sleep = { now += it },
        ).run("name")
        assertEquals(LiveRecording.End.StreamEnded, result.end)
        assertTrue(now - TWO_HOURS in 740_000..810_000, "ended at $now ms")
    }

    @Test
    fun givesUpAfterADayWithoutAudioAndTriesTheNewAddress() {
        var now = 0L
        val source = FakeSource { lost() }
        val result = LiveRecording(
            source, "a", "a", recorder("a"), clock = { now }, sleep = { now += it },
        ).run("name")
        assertEquals(LiveRecording.End.NeverStarted, result.end)
        assertEquals(emptyList(), result.files)
        assertEquals(0, File(root, "a").listFiles()!!.size)
        assertTrue(now - 24 * 60 * 60_000L in 0..1_830_000, "gave up after $now ms")
        assertEquals("a-new-address", source.opened.last())
    }

    private fun waiting(source: StreamSource, clock: () -> Long, sleep: (Long) -> Unit) =
        LiveRecording(
            source, "a", "a", recorder("a"), waitForStart = true, clock = clock, sleep = sleep,
        )

    @Test
    fun waitsForTheStreamToStartEvenThroughFailedChecks() {
        var now = 0L
        val start = 3 * 60 * 60_000L
        val end = start + 60 * 60_000L
        val source = FakeSource {
            assertTrue(now >= start, "connected while offline")
            object : AudioConnection {
                override fun read(buffer: ByteArray): Int {
                    now += 1_000
                    return if (now < end) 1 else -1
                }
                override fun close() = Unit
            }
        }
        source.status = {
            when (now) {
                in 0 until start / 2 -> StreamStatus.Offline("off")
                in start / 2 until start -> StreamStatus.Unknown("no network")
                in start until end -> StreamStatus.Online
                else -> StreamStatus.Offline("off")
            }
        }
        val changes = mutableListOf<Boolean>()
        val folder = File(root, "a")
        val recorder = StreamRecorder(folder, { Instant.ofEpochMilli(now) })
        val result = LiveRecording(
            source, "a", "a", recorder, waitForStart = true, onWaiting = { changes += it },
            clock = { now }, sleep = { now += it },
        ).run("name")

        assertEquals(LiveRecording.End.StreamEnded, result.end)
        assertEquals("name_19700101_030000.mp3", result.files.single().name)
        assertEquals("a-new-address", source.opened.first())
        assertEquals(listOf(true, false, true), changes)
    }

    /** Live during [times], in minutes, and connected only then. */
    private fun schedule(now: () -> Long, tick: (Long) -> Unit, vararg times: IntRange): FakeSource {
        fun isLive() = times.any { now() / 60_000 in it }
        val source = FakeSource {
            if (!isLive()) lost()
            object : AudioConnection {
                override fun read(buffer: ByteArray): Int {
                    tick(1_000)
                    return if (isLive()) 1 else -1
                }
                override fun close() = Unit
            }
        }
        source.status = { if (isLive()) StreamStatus.Online else StreamStatus.Offline("off") }
        return source
    }

    @Test
    fun savesEachSectionAndWaitsForTheNext() {
        for (startsLive in listOf(false, true)) {
            var now = if (startsLive) 10 * 60_000L else 0
            // A long first section, then a gap for Sunday school, then the service.
            val source = schedule({ now }, { now += it }, 10..29, 90..179)
            val folder = File(root, "$startsLive")
            val saved = mutableListOf<File>()
            val result = LiveRecording(
                source, "a", "a", StreamRecorder(folder, { Instant.ofEpochMilli(now) }),
                waitForStart = !startsLive,
                onSection = { file, end ->
                    assertEquals(LiveRecording.End.StreamEnded, end)
                    assertTrue(file.exists())
                    saved += file
                },
                clock = { now }, sleep = { now += it },
            ).run("name")

            assertEquals(LiveRecording.End.StreamEnded, result.end)
            assertEquals(saved, result.files)
            assertEquals(
                listOf("name_19700101_0010", "name_19700101_0130"),
                result.files.map { it.name.dropLast("00.mp3".length) },
            )
            assertEquals(listOf(20L, 90L), result.files.map { (it.length() + 30) / 60 })
            assertEquals(2, folder.listFiles()!!.size)
            assertTrue(now / 60_000 in 302..305, "ended at $now ms")
        }
    }

    @Test
    fun stopsWaitingAfterADayOrWhenAsked() {
        var now = 0L
        val source = FakeSource { lost() }
        source.status = { StreamStatus.Offline("off") }
        val late = waiting(source, { now }, { now += it }).run("name")
        assertEquals(LiveRecording.Result(LiveRecording.End.NeverStarted, emptyList()), late)
        assertEquals(24 * 60 * 60_000L, now)

        val recording = LiveRecording(source, "a", "a", recorder("a"), waitForStart = true)
        assertEquals(LiveRecording.State.WAITING, recording.state)
        val result = recording.runInBackground()
        recording.stop()
        assertEquals(LiveRecording.Result(LiveRecording.End.Stopped, emptyList()), result.await())
        assertEquals(0, source.opened.size)
    }

    @Test
    fun stopsWithTheAudioSavedWhenStorageRunsLow() {
        var now = 0L
        val source = FakeSource { chunks(1, 2, 3, 4, onRead = { now += 20_000 }) }
        val result = LiveRecording(
            source, "a", "a", recorder("a"), hasSpace = { now < 40_000 }, clock = { now },
        ).run("name")
        assertEquals(LiveRecording.End.LowStorage, result.end)
        assertContentEquals(byteArrayOf(1, 2), result.files.single().readBytes())
    }

    @Test
    fun aFullDiskEndsTheRecordingInsteadOfReconnecting() {
        val full = object : OutputStream() {
            override fun write(b: Int) = throw IOException("disk full")
        }
        val source = FakeSource { chunks(1) }
        val recorder = StreamRecorder(root, openFile = { full })
        assertEquals(
            LiveRecording.End.Failed("disk full"),
            LiveRecording(source, "a", "a", recorder).run("name").end,
        )
        assertEquals(1, source.opened.size)
    }

    @Test
    fun stopInterruptsTheWaitBetweenReconnects() {
        val source = FakeSource { lost() }
        val recording = LiveRecording(source, "a", "a", recorder("a"))
        val result = recording.runInBackground()
        waitUntil { recording.state == LiveRecording.State.RECONNECTING }
        recording.stop()
        assertEquals(LiveRecording.End.Stopped, result.await().end)
    }

    @Test
    fun onlyAcceptsRealAudioFromTheSite() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val base = "http://127.0.0.1:${server.address.port}"
        server.createContext("/") { exchange ->
            val path = exchange.requestURI.path
            exchange.responseHeaders.add("Content-Type", if (path == "/page.mp3") "text/html" else "audio/mpeg")
            val target = when (path) {
                "/moved.mp3" -> "/live.mp3"
                "/away.mp3" -> "$base/elsewhere"
                "/loop.mp3" -> "/loop.mp3"
                else -> null
            }
            target?.let { exchange.responseHeaders.add("Location", it) }
            exchange.sendResponseHeaders(
                when { target != null -> 302; path == "/gone.mp3" -> 404; else -> 200 }, 0,
            )
            exchange.responseBody.use {
                it.write(5)
                it.flush()
                if (path == "/stalled.mp3") Thread.sleep(600)
            }
        }
        server.executor = java.util.concurrent.Executors.newCachedThreadPool()
        server.start()
        try {
            val source = ListenToChurchSource(
                timeoutMs = 200, audioUrls = Regex(Regex.escape(base) + "/[a-z]+\\.mp3"),
            )
            val buffer = ByteArray(10)
            for (path in listOf("live", "moved")) {
                source.openAudio("$base/$path.mp3").use {
                    assertEquals(1, it.read(buffer))
                    assertEquals(5, buffer[0])
                    assertEquals(-1, it.read(buffer))
                }
            }
            for (path in listOf("away", "loop", "page", "gone")) {
                assertFailsWith<ConnectionLost>(path) { source.openAudio("$base/$path.mp3") }
            }
            source.openAudio("$base/stalled.mp3").use {
                it.read(buffer)
                assertFailsWith<ConnectionLost> { it.read(buffer) }
            }
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun folderAndFileNames() {
        assertEquals("window_rock", StreamRecorder.folderName("window_rock"))
        assertEquals("a.b", StreamRecorder.folderName("a.b."))
        assertEquals("_etc", StreamRecorder.folderName("../etc"))
        assertEquals("recording", StreamRecorder.folderName(".."))
        assertEquals(
            "CPS Window Rock" to Instant.parse("2026-12-26T03:09:50Z"),
            StreamRecorder.parseFileName("CPS_Window_Rock_20261226_030950.mp3"),
        )
        assertEquals("a", StreamRecorder.parseFileName("a_20261226_030950_1 (2).mp3")?.first)
        assertNull(StreamRecorder.parseFileName("song.mp3"))
    }
}
