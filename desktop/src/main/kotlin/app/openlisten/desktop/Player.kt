package app.openlisten.desktop

import app.openlisten.core.ConnectionLost
import app.openlisten.core.Lookup
import app.openlisten.core.ReconnectPolicy
import app.openlisten.core.StreamSource
import app.openlisten.core.StreamStatus
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.LineUnavailableException
import javax.sound.sampled.SourceDataLine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class PlayerUi(
    /** The stream's alias, or the path of a saved recording. */
    val id: String,
    val name: String,
    val label: String,
    /** Whether the button should say Pause. */
    val isOn: Boolean,
    /** Only for recordings. */
    val positionMs: Long = 0,
    val durationMs: Long = 0,
)

/** Plays one live stream or saved recording at a time. Call it from the main thread. */
class Player(private val source: StreamSource, private val captions: Captions) {
    private sealed interface Media {
        data class Live(val url: String) : Media
        data class Saved(val file: File, val durationMs: Long) : Media
    }

    private val _ui = MutableStateFlow<PlayerUi?>(null)
    val ui: StateFlow<PlayerUi?> = _ui

    private var media: Media? = null
    private var session: Session? = null

    fun playLive(alias: String, name: String, url: String) =
        play(PlayerUi(alias, name, "", false), Media.Live(url))

    fun playSaved(file: File, name: String, durationMs: Long, startMs: Long = 0) = play(
        PlayerUi(file.path, name, "", false, durationMs = durationMs), Media.Saved(file, durationMs), startMs,
    )

    private fun play(ui: PlayerUi, media: Media, startMs: Long = 0) {
        halt()
        captions.clear()
        _ui.value = ui
        this.media = media
        resume(startMs)
    }

    fun togglePlay() {
        val ui = _ui.value ?: return
        if (ui.isOn) {
            halt()
            _ui.value = _ui.value?.copy(label = "Paused", isOn = false)
        } else {
            val isAtEnd = ui.durationMs > 0 && ui.positionMs >= ui.durationMs
            resume(if (isAtEnd) 0 else ui.positionMs)
        }
    }

    fun seek(positionMs: Long) {
        val ui = _ui.value ?: return
        halt()
        _ui.value = ui.copy(positionMs = positionMs)
        if (ui.isOn) resume(positionMs)
    }

    fun close() {
        halt()
        media = null
        _ui.value = null
    }

    private fun halt() {
        session?.close()
        session = null
    }

    private fun resume(positionMs: Long) {
        val media = media ?: return
        _ui.value = _ui.value?.copy(
            label = if (media is Media.Live) "Connecting…" else "Playing",
            isOn = true, positionMs = positionMs,
        )
        session = Session(media, positionMs).also { it.start() }
    }

    /** Pausing ends the session, and playing again starts a new one. */
    private inner class Session(
        private val media: Media,
        private val startMs: Long,
    ) : Thread("player"), Closeable {
        private val closed = CountDownLatch(1)
        private val isClosed get() = closed.count == 0L
        private var output: SourceDataLine? = null
        private var input: Closeable? = null

        init {
            isDaemon = true
        }

        override fun close() {
            val (input, output) = synchronized(this) {
                closed.countDown()
                input to output
            }
            // In this order, so that nothing more is heard while the connection closes.
            output?.stop()
            output?.flush()
            output?.close()
            // Closing a socket can wait for the network, so not on the main thread.
            if (input != null) Thread { runCatching { input.close() } }.apply { isDaemon = true }.start()
        }

        override fun run() {
            try {
                when (media) {
                    is Media.Live -> playLive(media.url)
                    is Media.Saved -> playSaved(media)
                }
            } catch (e: LineUnavailableException) {
                show { it.copy(label = "Couldn't use the sound output", isOn = false) }
            } catch (e: IllegalArgumentException) {
                // Java's way of saying that there is no sound output at all.
                show { it.copy(label = "Couldn't find a sound output", isOn = false) }
            } finally {
                synchronized(this) { output }?.close()
            }
        }

        private fun playSaved(media: Media.Saved) {
            try {
                media.file.inputStream().use { file ->
                    if (media.durationMs > 0) {
                        file.channel.position(media.file.length() * startMs / media.durationMs)
                    }
                    playAll(file.buffered()) {
                        val played = (output?.microsecondPosition ?: 0) / 1_000
                        val now = (startMs + played).coerceAtMost(media.durationMs)
                        // Whole seconds are enough for the screen.
                        show { if (now / 1_000 == it.positionMs / 1_000) it else it.copy(positionMs = now) }
                    }
                }
                if (!isClosed) output?.drain()
                show { it.copy(label = "Finished", isOn = false, positionMs = it.durationMs) }
            } catch (_: IOException) {
                show { it.copy(label = "Couldn't play this recording", isOn = false) }
            }
        }

        private fun playLive(firstUrl: String) {
            val alias = _ui.value?.id ?: return
            val policy = ReconnectPolicy()
            var url = firstUrl
            var failures = 0
            while (!isClosed) {
                failures++
                try {
                    source.openAudio(url).use { audio ->
                        val stream = object : InputStream() {
                            private val one = ByteArray(1)
                            override fun read() = if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
                            override fun read(target: ByteArray, offset: Int, length: Int): Int {
                                val chunk = if (offset == 0 && length == target.size) target
                                else ByteArray(length)
                                val count = audio.read(chunk)
                                if (count > 0 && chunk !== target) chunk.copyInto(target, offset, 0, count)
                                return count
                            }
                        }
                        if (!keep(audio)) return
                        playAll(stream.buffered()) {
                            failures = 0
                            policy.onHealthy()
                            show { if (it.label == "Playing") it else it.copy(label = "Playing") }
                        }
                    }
                } catch (_: ConnectionLost) {
                    // Fall through and reconnect.
                }
                if (isClosed) return
                show { it.copy(label = "Reconnecting…") }
                val status = source.status(alias)
                when (val next = policy.onDropped(status, System.nanoTime() / 1_000_000)) {
                    is ReconnectPolicy.Decision.RetryIn ->
                        if (closed.await(next.delayMs, TimeUnit.MILLISECONDS)) return
                    ReconnectPolicy.Decision.GiveUp -> {
                        show { it.copy(label = "The stream ended", isOn = false) }
                        return
                    }
                }
                // The stream may have come back on another server.
                if (failures > 1 && status is StreamStatus.Online) {
                    (source.lookup(alias) as? Lookup.Found)?.stream?.audioUrl?.let { url = it }
                }
            }
        }

        /** Returns once the input has ended or this session is closed. */
        private fun playAll(input: InputStream, onFrame: () -> Unit) {
            captions.gap()
            val reader = Mp3Reader(input)
            var bytes = ByteArray(0)
            while (!isClosed) {
                val pcm = reader.next() ?: return
                val line = outputFor(pcm) ?: return
                captions.hear(pcm)
                if (bytes.size < pcm.length * 2) bytes = ByteArray(pcm.length * 2)
                for (i in 0 until pcm.length) {
                    val sample = pcm.samples[i].toInt()
                    bytes[i * 2] = sample.toByte()
                    bytes[i * 2 + 1] = (sample shr 8).toByte()
                }
                line.write(bytes, 0, pcm.length * 2) // waits while the buffer is full
                if (!isClosed) onFrame()
            }
        }

        private fun outputFor(pcm: Pcm): SourceDataLine? {
            val format = AudioFormat(pcm.rate.toFloat(), 16, pcm.channels, true, false)
            output?.let { if (it.format.matches(format)) return it }
            output?.drain()
            output?.close()
            val line = AudioSystem.getSourceDataLine(format)
            // The captions hear the audio before this buffer, which hides some of their lag.
            line.open(format, (pcm.rate * format.frameSize * BUFFER_SECONDS).toInt() / 4 * 4)
            val isKept = synchronized(this) {
                if (!isClosed) output = line
                !isClosed
            }
            if (!isKept) {
                line.close()
                return null
            }
            line.start()
            return line
        }

        private fun keep(connection: Closeable): Boolean = synchronized(this) {
            if (!isClosed) input = connection
            !isClosed
        }

        /** A session that was closed must not overwrite what replaced it. */
        private fun show(change: (PlayerUi) -> PlayerUi) = synchronized(this) {
            if (!isClosed) _ui.value = _ui.value?.let(change)
        }
    }

    private companion object {
        const val BUFFER_SECONDS = 1f
    }
}
