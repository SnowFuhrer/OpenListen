package app.openlisten.core

import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Records one stream over its own connection until it is over or [stop] is called.
 *
 * Some churches go live before Sunday school, then turn it off until the service. Nothing
 * says which section is the service, so each one is saved as its own file, and the recording
 * then waits in case another starts. With [waitForStart], it also waits for the first one.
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
    /** Called on the recording's thread when a section is saved and the wait for another begins. */
    private val onSection: (File, End) -> Unit = { _, _ -> },
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    sleep: ((Long) -> Unit)? = null,
) {
    enum class State { WAITING, CONNECTING, RECORDING, RECONNECTING, FINISHED }

    sealed interface End {
        data object Stopped : End

        /** For a whole recording, this means that no other section started in time. */
        data object StreamEnded : End

        /** Only ends a section, never a whole recording. */
        data object NoAudio : End
        data object NeverStarted : End
        data object LowStorage : End
        data class Failed(val reason: String) : End
    }

    /** [files] has one file for each section, and is empty if no audio was received. */
    data class Result(val end: End, val files: List<File>)

    @Volatile
    var state = if (waitForStart) State.WAITING else State.CONNECTING
        private set

    /** The size of the section being recorded. */
    @Volatile
    var bytes = 0L
        private set

    /** How many sections have been saved so far. */
    @Volatile
    var sections = 0
        private set

    private val stopSignal = CountDownLatch(1)
    private val isStopped get() = stopSignal.count == 0L
    private val sleep = sleep ?: { stopSignal.await(it, TimeUnit.MILLISECONDS) }

    // Only used on the recording's thread.
    private val files = mutableListOf<File>()

    @Volatile
    private var connection: AudioConnection? = null

    /** Asks [run] to finish. Closes a socket, so don't call it on Android's main thread. */
    fun stop() {
        stopSignal.countDown()
        connection?.close()
    }

    fun run(name: String): Result {
        val end = try {
            if (hasSpace()) recordSections(name) else End.LowStorage
        } catch (e: Exception) {
            // Whatever goes wrong here, keep the audio and leave other recordings alone.
            if (isStopped) End.Stopped else End.Failed(e.message ?: e.javaClass.simpleName)
        }
        state = State.FINISHED
        recorder.stop()?.let { files += it }
        return Result(end, files)
    }

    private fun recordSections(name: String): End {
        var deadline = clock() + MAX_WAIT_MS
        var isLive = !waitForStart
        while (true) {
            if (!isLive) {
                state = State.WAITING
                onWaiting(true)
                waitUntilLive(deadline)?.let { return it }
                if (!hasSpace()) return End.LowStorage
                state = State.CONNECTING
                onWaiting(false)
            }
            isLive = false
            // Only now, so that the file is named after the time the section started.
            recorder.start(name)
            val end = record()
            if (end != End.StreamEnded && end != End.NoAudio) return end
            recorder.stop()?.let {
                files += it
                sections = files.size
                bytes = 0
                deadline = clock() + MAX_GAP_MS
                onSection(it, end)
            }
        }
    }

    /** Returns null once the stream is live. A failed check only means trying again. */
    private fun waitUntilLive(deadline: Long): End? {
        while (!isStopped) {
            if (clock() >= deadline) return if (files.isEmpty()) End.NeverStarted else End.StreamEnded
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

        /** Sunday school, with room to spare. */
        const val MAX_GAP_MS = 2 * 60 * 60_000L
    }
}
