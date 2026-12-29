package app.openlisten.desktop

import app.openlisten.core.FileSetDownload
import app.openlisten.core.Mp3Cutter
import app.openlisten.core.Mp3Part
import app.openlisten.core.Section
import app.openlisten.core.SoundKind
import app.openlisten.core.SoundModel
import app.openlisten.core.SoundWindows
import app.openlisten.core.SplitNames
import com.k2fsa.sherpa.onnx.AudioTagging
import com.k2fsa.sherpa.onnx.AudioTaggingConfig
import com.k2fsa.sherpa.onnx.AudioTaggingModelConfig
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class SplitSource(val file: File, val title: String)

sealed interface SplitState {
    /** [problem] is why the last file couldn't be split, if it couldn't. */
    data class Idle(val problem: String? = null) : SplitState

    /** [progress] is null while there is no telling. */
    data class Working(val title: String, val step: String, val progress: Float?) : SplitState

    /** [picked] is what to save. [notice] is how saving went, and [folder] where to. */
    data class Found(
        val source: SplitSource,
        val sections: List<Section>,
        val picked: Set<Section> = sections.filter { it.kind != SoundKind.MUSIC }.toSet(),
        val notice: String? = null,
        val folder: File? = null,
    ) : SplitState
}

/**
 * Finds the singing and the talking in an audio file, on this computer, and saves the
 * sections the user picks. MP3 needs nothing else. Other formats need FFmpeg.
 *
 * Call it from the main thread.
 */
class SplitTool(private val scope: CoroutineScope, private val root: File = Folders.recordings) {
    private val folder = File(Folders.data, "tools/${SoundModel.NAME}")
    private val model = FileSetDownload(folder, SoundModel.FILES)
    private var job: Job? = null

    val downloadBytes = model.totalBytes

    private val _state = MutableStateFlow<SplitState>(SplitState.Idle())
    val state: StateFlow<SplitState> = _state

    /** Goes up whenever files may have been saved. */
    private val _saves = MutableStateFlow(0)
    val saves: StateFlow<Int> = _saves

    fun find(source: SplitSource) = work(SplitState.Idle()) { job ->
        fun show(step: String, progress: Float?) {
            if (job.isActive) _state.value = SplitState.Working(source.title, step, progress)
        }
        show("Opening…", null)
        val sections = withContext(Dispatchers.IO) {
            if (!source.file.isMp3 && !hasFfmpeg()) {
                throw IOException("files other than MP3 need FFmpeg, which isn't installed")
            }
            model.run { bytes ->
                if (bytes < model.totalBytes) show("Downloading the model…", bytes.toFloat() / model.totalBytes)
                job.isActive
            }
            job.ensureActive()
            show("Listening for singing and talking…", null)
            analyse(source.file, job) { show("Listening for singing and talking…", it) }
        }
        SplitState.Found(source, sections)
    }

    fun pick(found: SplitState.Found, sections: Set<Section>) {
        if (_state.value == found) _state.value = found.copy(picked = sections)
    }

    fun save(found: SplitState.Found) = work(found) { job ->
        val sections = found.sections.filter { it in found.picked }
        _state.value = SplitState.Working(found.source.title, "Saving…", null)
        val folder = withContext(Dispatchers.IO) { export(found, sections, job) }
        val files = if (sections.size == 1) "1 file" else "${sections.size} files"
        found.copy(notice = "Saved $files to $folder.", folder = folder)
    }

    fun cancel() {
        job?.cancel()
    }

    fun reset() {
        if (job?.isActive != true) _state.value = SplitState.Idle()
    }

    /** Runs one thing at a time. Goes back to [before] if it is cancelled or fails. */
    private fun work(before: SplitState, block: suspend (Job) -> SplitState) {
        if (job?.isActive == true) return
        job = scope.launch {
            _state.value = try {
                block(coroutineContext[Job]!!)
            } catch (_: CancellationException) {
                before
            } catch (e: Exception) {
                failed(before, e)
            } catch (e: LinkageError) {
                failed(before, e)
            }
            _saves.value++
        }
    }

    private fun failed(before: SplitState, e: Throwable): SplitState {
        val problem = "That didn't work: ${e.message ?: e.javaClass.simpleName}"
        return if (before is SplitState.Found) before.copy(notice = problem, folder = null) else SplitState.Idle(problem)
    }

    private val File.isMp3 get() = extension.equals("mp3", ignoreCase = true)

    private fun analyse(file: File, job: Job, onProgress: (Float?) -> Unit): List<Section> {
        val tagger = AudioTagging(
            AudioTaggingConfig.builder()
                .setModel(
                    AudioTaggingModelConfig.builder()
                        .setCED(File(folder, SoundModel.MODEL).path)
                        .setNumThreads(2)
                        .setDebug(false)
                        .build(),
                )
                .setLabels(File(folder, SoundModel.LABELS).path)
                .setTopK(SoundModel.SOUNDS)
                .build(),
        )
        try {
            val windows = SoundWindows { samples, rate ->
                job.ensureActive()
                val stream = tagger.createStream()
                try {
                    stream.acceptWaveform(samples, rate)
                    SoundModel.Scores().apply {
                        tagger.compute(stream, SoundModel.SOUNDS).forEach { add(it.index, it.prob) }
                    }
                } finally {
                    stream.release()
                }
            }
            if (file.isMp3) decodeMp3(file, windows, onProgress) else decodeOther(file, windows, onProgress)
            if (windows.durationMs == 0L) throw IOException("there is no audio in that file")
            return windows.sections()
        } finally {
            tagger.release()
        }
    }

    private fun decodeMp3(file: File, windows: SoundWindows, onProgress: (Float?) -> Unit) {
        val totalBytes = file.length().toFloat()
        file.inputStream().use { input ->
            val reader = Mp3Reader(input.buffered())
            while (true) {
                val pcm = reader.next() ?: return
                windows.add(pcm.samples, pcm.length, pcm.rate, pcm.channels)
                onProgress((input.channel.position() / totalBytes).coerceAtMost(1f))
            }
        }
    }

    private fun decodeOther(file: File, windows: SoundWindows, onProgress: (Float?) -> Unit) {
        val process = ffmpeg("-i", file.path, "-vn", "-ac", "1", "-ar", "$RATE", "-f", "s16le", "-")
        try {
            val bytes = ByteArray(RATE) // half a second
            val samples = ShortArray(bytes.size / 2)
            while (true) {
                val count = process.inputStream.readNBytes(bytes, 0, bytes.size) / 2
                if (count == 0) return
                for (i in 0 until count) {
                    samples[i] = ((bytes[i * 2].toInt() and 0xFF) or (bytes[i * 2 + 1].toInt() shl 8)).toShort()
                }
                windows.add(samples, count, RATE, 1)
                onProgress(null)
            }
        } finally {
            process.destroy()
        }
    }

    /** Into a new folder every time, so that nothing is ever overwritten. */
    private fun export(found: SplitState.Found, sections: List<Section>, job: Job): File {
        val source = found.source.file
        val existing = generateSequence(root) { it.parentFile }.first { it.exists() }
        if (existing.usableSpace < source.length() + SPARE_BYTES) throw IOException("there isn't enough free storage")
        val name = SplitNames.folder(source.name)
        val folder = generateSequence(1) { it + 1 }
            .map { File(root, if (it == 1) name else name.replace("_split", "_${it}_split")) }
            .first { !it.exists() }
        if (!folder.mkdirs()) throw IOException("can't create $folder")
        fun file(section: Section) = File(
            folder, SplitNames.file(found.sections.indexOf(section) + 1, section, source.extension.lowercase()),
        )
        try {
            if (source.isMp3) {
                val parts = sections.map { section ->
                    Mp3Part(section.startMs, section.endMs) { file(section).outputStream().buffered() }
                }
                source.inputStream().use { Mp3Cutter.cut(it, parts) { job.isActive } }
            } else {
                sections.forEach { section ->
                    job.ensureActive()
                    val process = ffmpeg(
                        "-ss", "${section.startMs / 1_000.0}", "-i", source.path,
                        "-t", "${section.durationMs / 1_000.0}", "-vn", "-c:a", "copy", file(section).path,
                    )
                    if (process.waitFor() != 0) throw IOException("FFmpeg couldn't copy that part of the file")
                }
            }
            job.ensureActive()
        } catch (e: Exception) {
            folder.deleteRecursively()
            throw e
        }
        return folder
    }

    private fun hasFfmpeg() = try {
        ffmpeg("-version").waitFor() == 0
    } catch (_: IOException) {
        false
    }

    private fun ffmpeg(vararg arguments: String): Process =
        ProcessBuilder("ffmpeg", "-v", "error", "-nostdin", *arguments)
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .start()

    private companion object {
        const val RATE = 16_000
        const val SPARE_BYTES = 100L * 1024 * 1024
    }
}
