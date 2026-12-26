package app.openlisten.core

import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Records one stream over its own connection until it ends or [stop] is called.
 *
 * With [waitForStart], it first waits for the stream to go live. A stream that ends again
 * within minutes was probably a sound check, so then it waits for the real start and adds
 * that to the same file.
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
    private val waitForStart: Boolean = false,
    /** Called on the recording's thread when waiting begins (true) or ends (false). */
    private val onWaiting: (Boolean) -> Unit = {},
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    sleep: ((Long) -> Unit)? = null,
) {
    enum class State { WAITING, CONNECTING, RECORDING, RECONNECTING, FINISHED }

    sealed interface End {
        data object Stopped : End
        data object StreamEnded : End
        data object NoAudio : End
        data object NeverStarted : End
        data object LowStorage : End
        data class Failed(val reason: String) : End
    }

    /** [file] is null if no audio was received. */
    data class Result(val end: End, val file: File?)

    @Volatile
    var state = if (waitForStart) State.WAITING else State.CONNECTING
        private set

    @Volatile
    var bytes = 0L
        private set

    private val stopSignal = CountDownLatch(1)
    private val isStopped get() = stopSignal.count == 0L
    private val sleep = sleep ?: { stopSignal.await(it, TimeUnit.MILLISECONDS) }

    // Only used on the recording's thread.
    private var firstAudioAt: Long? = null
    private var lastAudioAt = 0L

    @Volatile
    private var connection: AudioConnection? = null

    /** Asks [run] to finish. Closes a socket, so don't call it on Android's main thread. */
    fun stop() {
        stopSignal.countDown()
        connection?.close()
    }

    fun run(name: String): Result {
        val end = try {
            when {
                !hasSpace() -> End.LowStorage
                waitForStart -> waitAndRecord(name)
                else -> {
                    recorder.start(name)
                    record()
                }
            }
        } catch (e: Exception) {
            // Whatever goes wrong here, keep the audio and leave other recordings alone.
            if (isStopped) End.Stopped else End.Failed(e.message ?: e.javaClass.simpleName)
        }
        state = State.FINISHED
        return Result(end, recorder.stop())
    }

    private fun waitAndRecord(name: String): End {
        val deadline = clock() + MAX_WAIT_MS
        while (true) {
            state = State.WAITING
            onWaiting(true)
            waitUntilLive(deadline)?.let { return it }
            if (!hasSpace()) return End.LowStorage
            // Only now, so that the file is named after the time the stream started.
            recorder.start(name)
            state = State.CONNECTING
            onWaiting(false)
            firstAudioAt = null
            val end = record()
            val heardMs = firstAudioAt?.let { lastAudioAt - it } ?: 0
            val mayStartAgain = end == End.StreamEnded || end == End.NoAudio
            if (!mayStartAgain || heardMs >= SOUND_CHECK_MS) return end
        }
    }

    /** Returns null once the stream is live. A failed check only means trying again. */
    private fun waitUntilLive(deadline: Long): End? {
        while (!isStopped) {
            if (clock() >= deadline) return End.NeverStarted
            if (source.status(alias) is StreamStatus.Online) {
                findAddress()
                return if (isStopped) End.Stopped else null
            }
            sleep(CHECK_EVERY_MS)
        }
        return End.Stopped
    }

    /** The stream may have come back on another server. */
    private fun findAddress() {
        (source.lookup(alias) as? Lookup.Found)?.stream?.audioUrl?.let { audioUrl = it }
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
            if (failures > 1 && status is StreamStatus.Online) findAddress()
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
            lastAudioAt = clock()
            if (firstAudioAt == null) firstAudioAt = lastAudioAt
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
        const val MAX_WAIT_MS = 24 * 60 * 60_000L
        const val SOUND_CHECK_MS = 10 * 60_000L
    }
}
