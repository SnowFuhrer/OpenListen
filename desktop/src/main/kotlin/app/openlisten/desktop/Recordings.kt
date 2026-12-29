package app.openlisten.desktop

import app.openlisten.core.LiveRecording
import app.openlisten.core.LiveRecording.End
import app.openlisten.core.SplitNames
import app.openlisten.core.Stream
import app.openlisten.core.StreamRecorder
import app.openlisten.core.StreamSource
import java.io.File
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors

/** [startedAt] is when it began recording, or waiting if [isWaiting]. */
data class ActiveRecording(
    val alias: String,
    val name: String,
    val live: LiveRecording,
    val isWaiting: Boolean,
    val startedAt: Long = System.nanoTime(),
)

data class SavedRecording(
    val file: File,
    val name: String,
    val startedAt: Instant,
    val durationMs: Long,
)

data class RecordingFolder(val alias: String, val recordings: List<SavedRecording>)

/**
 * Runs any number of recordings side by side, straight into [root], with a folder for each
 * stream. Call it from the main thread.
 */
class Recordings(
    private val source: StreamSource,
    private val scope: CoroutineScope,
    val root: File = Folders.recordings,
) {
    // Each recording blocks a thread, and the shared pool only has so many.
    private val threads = Executors.newCachedThreadPool { Thread(it, "recording").apply { isDaemon = true } }
        .asCoroutineDispatcher()

    private val _active = MutableStateFlow(emptyList<ActiveRecording>())
    val active: StateFlow<List<ActiveRecording>> = _active

    private val _messages = MutableStateFlow(emptyList<String>())
    val messages: StateFlow<List<String>> = _messages

    /** Goes up whenever a recording has been saved. */
    private val _saved = MutableStateFlow(0)
    val saved: StateFlow<Int> = _saved

    init {
        folders().forEach { StreamRecorder(it).recover() }
    }

    /** If the stream isn't live yet, this waits until it is. */
    fun start(stream: Stream) {
        val audioUrl = stream.audioUrl ?: return
        if (_active.value.any { it.alias == stream.alias }) return
        val folder = File(root, StreamRecorder.folderName(stream.alias))
        val live = LiveRecording(
            source, stream.alias, audioUrl, StreamRecorder(folder), hasSpace = { hasSpace(folder) },
            waitForStart = !stream.isLive, onWaiting = { setWaiting(stream.alias, it) },
            onSection = { _, end -> scope.launch { announceSection(stream, folder, end) } },
        )
        _active.update { it + ActiveRecording(stream.alias, stream.name, live, !stream.isLive) }
        scope.launch {
            val result = withContext(threads) { live.run(stream.name) }
            _saved.update { it + 1 }
            val message = describe(stream.name, folder, result)
            tell(message)
            if (result.end != End.Stopped) {
                notify("Recording finished", message)
            }
            _active.update { list -> list.filter { it.live !== live } }
        }
    }

    /** The recording goes on, but what it has so far can be played already. */
    private fun announceSection(stream: Stream, folder: File, end: End) {
        _saved.update { it + 1 }
        val reason = if (end == End.NoAudio) "No audio for 30 minutes." else "The stream ended."
        val message = "${stream.name}: $reason Saved to $folder."
        tell(message)
        notify("Recording saved", message)
    }

    private fun tell(message: String) = _messages.update { (it + message).takeLast(5) }

    private fun notify(title: String, message: String) {
        if (isWindows) Windows.notify(title, message)
        else launch("notify-send", "--app-name=OpenListen", "--icon=openlisten", title, message)
    }

    private fun setWaiting(alias: String, isWaiting: Boolean) = _active.update { list ->
        list.map {
            if (it.alias != alias || it.isWaiting == isWaiting) it
            else it.copy(isWaiting = isWaiting, startedAt = System.nanoTime())
        }
    }

    fun stop(recording: ActiveRecording) {
        scope.launch(Dispatchers.IO) { recording.live.stop() }
    }

    /** Returns once every file is finished. */
    suspend fun stopAll() {
        _active.value.forEach(::stop)
        _active.first { it.isEmpty() }
    }

    fun clearMessages() {
        _messages.value = emptyList()
    }

    /** Newest first. Blocks. */
    fun load(): List<RecordingFolder> = folders().map { folder ->
        RecordingFolder(
            folder.name,
            StreamRecorder(folder).finishedFiles().map { file ->
                val parsed = StreamRecorder.parseFileName(file.name)
                SavedRecording(
                    file,
                    name = parsed?.first ?: file.nameWithoutExtension,
                    startedAt = parsed?.second ?: Instant.ofEpochMilli(file.lastModified()),
                    durationMs = Mp3Reader.durationMs(file),
                )
            }.let { found ->
                if (SplitNames.isSplitFolder(folder.name)) found.sortedBy { it.name }
                else found.sortedByDescending { it.startedAt }
            },
        )
    }.filter { it.recordings.isNotEmpty() }.sortedByDescending { it.recordings.first().startedAt }

    private fun folders(): List<File> = root.listFiles { f -> f.isDirectory }.orEmpty().toList()

    private fun hasSpace(folder: File): Boolean {
        // The folder may not exist yet, and a missing one counts as having no space.
        val existing = generateSequence(folder) { it.parentFile }.firstOrNull { it.exists() }
        return existing != null && existing.usableSpace > MIN_FREE_BYTES
    }

    private fun describe(name: String, folder: File, result: LiveRecording.Result): String {
        val reason = when (val end = result.end) {
            End.Stopped -> null
            End.StreamEnded -> "The stream didn't start again within 2 hours, so recording stopped."
            End.NoAudio -> "No audio for 30 minutes, so recording stopped."
            End.NeverStarted -> "The stream didn't start within 24 hours, so recording stopped."
            End.LowStorage -> "Storage is almost full, so recording stopped."
            is End.Failed -> "Recording stopped: ${end.reason}."
        }
        val outcome = if (result.files.isEmpty()) "Nothing was recorded." else "Saved to $folder."
        return "$name: " + listOfNotNull(reason, outcome).joinToString(" ")
    }

    private companion object {
        const val MIN_FREE_BYTES = 500L * 1024 * 1024
    }
}
