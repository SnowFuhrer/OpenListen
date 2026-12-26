package app.openlisten.core

import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Records one stream over its own connection until it ends or [stop] is called.
 *
 * [run] blocks, so give each recording its own thread. Everything else is safe to
 * call from any thread.
 */
class LiveRecording(
    private val source: StreamSource,
    private val alias: String,
    private var audioUrl: String,
    private val recorder: StreamRecorder,
    /** Checked regularly, and the recording ends once it returns false. */
    private val hasSpace: () -> Boolean = { true },
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    sleep: ((Long) -> Unit)? = null,
) {
    enum class State { CONNECTING, RECORDING, RECONNECTING, FINISHED }

    sealed interface End {
        data object Stopped : End
        data object StreamEnded : End
        data object NoAudio : End
        data object LowStorage : End
        data class Failed(val reason: String) : End
    }

    /** [file] is null if no audio was received. */
    data class Result(val end: End, val file: File?)

    @Volatile
    var state = State.CONNECTING
        private set

    @Volatile
    var bytes = 0L
        private set

    private val stopSignal = CountDownLatch(1)
    private val isStopped get() = stopSignal.count == 0L
    private val sleep = sleep ?: { stopSignal.await(it, TimeUnit.MILLISECONDS) }

    @Volatile
    private var connection: AudioConnection? = null

    /** Asks [run] to finish. Closes a socket, so don't call it on Android's main thread. */
    fun stop() {
        stopSignal.countDown()
        connection?.close()
    }

    fun run(name: String): Result {
        val end = try {
            if (hasSpace()) {
                recorder.start(name)
                record()
            } else {
                End.LowStorage
            }
        } catch (e: Exception) {
            // Whatever goes wrong here, keep the audio and leave other recordings alone.
            if (isStopped) End.Stopped else End.Failed(e.message ?: e.javaClass.simpleName)
        }
        state = State.FINISHED
        return Result(end, recorder.stop())
    }

    private fun record(): End {
        val policy = ReconnectPolicy()
        var failures = 0
        while (true) {
            val before = bytes
            try {
                source.openAudio(audioUrl).use { audio ->
                    connection = audio
                    copy(audio, policy)?.let { return it }
                }
            } catch (_: ConnectionLost) {
                // Fall through and reconnect.
            } finally {
                connection = null
            }
            if (isStopped) return End.Stopped
            state = State.RECONNECTING
            failures = if (bytes > before) 1 else failures + 1

            val status = source.status(alias)
            when (val next = policy.onDropped(status, clock())) {
                ReconnectPolicy.Decision.GiveUp ->
                    return if (status is StreamStatus.Offline) End.StreamEnded else End.NoAudio
                is ReconnectPolicy.Decision.RetryIn -> sleep(next.delayMs)
            }
            if (isStopped) return End.Stopped
            // The stream may have come back on another server.
            if (failures > 1 && status is StreamStatus.Online) {
                (source.lookup(alias) as? Lookup.Found)?.stream?.audioUrl?.let { audioUrl = it }
            }
        }
    }

    /** Returns null if the connection ended but the recording should go on. */
    private fun copy(audio: AudioConnection, policy: ReconnectPolicy): End? {
        val buffer = ByteArray(8 * 1024)
        var lastCheck = clock()
        while (!isStopped) {
            val count = audio.read(buffer)
            if (count < 0) return null
            if (count == 0) continue
            recorder.write(buffer, 0, count)
            bytes += count
            state = State.RECORDING
            policy.onAudio()

            // The server can send endless silence for an offline stream, so ask the site too.
            if (clock() - lastCheck >= CHECK_EVERY_MS) {
                if (!hasSpace()) return End.LowStorage
                if (policy.isOver(source.status(alias), clock())) return End.StreamEnded
                lastCheck = clock()
            }
        }
        return End.Stopped
    }

    private companion object {
        const val CHECK_EVERY_MS = 30_000L
    }
}
