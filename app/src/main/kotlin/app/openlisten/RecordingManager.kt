package app.openlisten

import android.content.Context
import android.os.SystemClock
import app.openlisten.core.LiveRecording
import app.openlisten.core.LiveRecording.End
import app.openlisten.core.Stream
import app.openlisten.core.StreamRecorder
import app.openlisten.core.StreamSource
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Stays in the list until its file is saved. [startedAt] is when it began recording, or
 * waiting if [isWaiting].
 */
data class ActiveRecording(
    val alias: String,
    val name: String,
    val live: LiveRecording,
    val isWaiting: Boolean,
    val startedAt: Long = SystemClock.elapsedRealtime(),
)

/**
 * Runs any number of recordings side by side, each into private storage first, then
 * moves finished files to Music/OpenListen. Call it from the main thread.
 */
class RecordingManager(
    private val context: Context,
    private val source: StreamSource,
    private val library: RecordingLibrary,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val exportLock = Mutex()
    private val root = File(context.filesDir, "recordings")

    private val _active = MutableStateFlow(emptyList<ActiveRecording>())
    val active: StateFlow<List<ActiveRecording>> = _active

    private val _messages = MutableStateFlow(emptyList<String>())
    val messages: StateFlow<List<String>> = _messages

    /** Goes up whenever files may have been added to the library. */
    private val _exports = MutableStateFlow(0)
    val exports: StateFlow<Int> = _exports

    init {
        folders().forEach { StreamRecorder(it).recover() }
        scope.launch { export() }
    }

    /** If the stream isn't live yet, this waits until it is. */
    fun start(stream: Stream) {
        val audioUrl = stream.audioUrl ?: return
        if (isRecording(stream.alias)) return
        try {
            RecordingService.start(context)
        } catch (e: IllegalStateException) {
            // Android only allows this while the app is on screen.
            tell("${stream.name}: open the app and press Record again")
            return
        }
        val folder = File(root, StreamRecorder.folderName(stream.alias))
        val live = LiveRecording(
            source, stream.alias, audioUrl, StreamRecorder(folder),
            hasSpace = ::hasSpace, waitForStart = !stream.isLive,
            onWaiting = { setWaiting(stream.alias, it) },
            onSection = { file, end -> scope.launch { announceSection(stream, folder.name, file, end) } },
            clock = SystemClock::elapsedRealtime,
        )
        _active.update { it + ActiveRecording(stream.alias, stream.name, live, !stream.isLive) }
        scope.launch {
            val result = withContext(Dispatchers.IO) { live.run(stream.name) }
            export()
            val message = describe(stream.name, folder.name, result)
            tell(message)
            if (result.end != End.Stopped) Notifications.finished(context, stream.alias, "Recording finished", message)
            _active.update { list -> list.filter { it.live !== live } }
        }
    }

    /** The recording goes on, but what it has so far can be played already. */
    private suspend fun announceSection(stream: Stream, folder: String, file: File, end: End) {
        export()
        val reason = if (end == End.NoAudio) "No audio for 30 minutes." else "The stream ended."
        val message = "${stream.name}: $reason ${outcome(folder, listOf(file))}"
        tell(message)
        Notifications.finished(context, stream.alias, "Recording saved", message)
    }

    private fun setWaiting(alias: String, isWaiting: Boolean) = _active.update { list ->
        list.map {
            if (it.alias != alias || it.isWaiting == isWaiting) it
            else it.copy(isWaiting = isWaiting, startedAt = SystemClock.elapsedRealtime())
        }
    }

    fun isRecording(alias: String) = _active.value.any { it.alias == alias }

    fun stop(recording: ActiveRecording) {
        scope.launch(Dispatchers.IO) { recording.live.stop() }
    }

    fun stopAll() = _active.value.forEach(::stop)

    fun clearMessages() {
        _messages.value = emptyList()
    }

    private fun tell(message: String) = _messages.update { (it + message).takeLast(5) }

    private fun describe(name: String, folder: String, result: LiveRecording.Result): String {
        val reason = when (val end = result.end) {
            End.Stopped -> null
            End.StreamEnded -> "The stream didn't start again within 2 hours, so recording stopped."
            End.NoAudio -> "No audio for 30 minutes, so recording stopped."
            End.NeverStarted -> "The stream didn't start within 24 hours, so recording stopped."
            End.LowStorage -> "Storage is almost full, so recording stopped."
            is End.Failed -> "Recording stopped: ${end.reason}."
        }
        return "$name: " + listOfNotNull(reason, outcome(folder, result.files)).joinToString(" ")
    }

    private fun outcome(folder: String, files: List<File>): String = when {
        files.isEmpty() -> "Nothing was recorded."
        // Exporting deletes the private copy, so it only still exists if that failed.
        files.any { it.exists() } ->
            "Couldn't move it to Music yet. The app will try again next time it opens."
        else -> "Saved to ${RecordingLibrary.ROOT}/$folder."
    }

    /** Leaves room for the second copy that exists while a file is being exported. */
    private fun hasSpace(): Boolean {
        val largest = _active.value.maxOfOrNull { it.live.bytes } ?: 0
        return context.filesDir.usableSpace - largest > MIN_FREE_BYTES
    }

    /** The top folder only holds files from before each stream had its own. */
    private fun folders(): List<File> =
        listOf(root) + root.listFiles { f -> f.isDirectory }.orEmpty()

    /** Anything that fails stays in private storage and is tried again next time. */
    private suspend fun export() = exportLock.withLock {
        withContext(Dispatchers.IO) {
            for (folder in folders()) {
                for (file in StreamRecorder(folder).finishedFiles()) {
                    try {
                        library.add(file, folder.name.takeIf { folder != root })
                        file.delete()
                    } catch (_: Exception) {
                        // MediaStore also throws unchecked exceptions, and one bad file
                        // mustn't hold up the others.
                    }
                }
            }
        }
        _exports.update { it + 1 }
    }

    private companion object {
        const val MIN_FREE_BYTES = 500L * 1024 * 1024
    }
}
