package app.openlisten

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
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
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** [fileName] also names the folder that the sections are saved in. */
data class SplitSource(val uri: Uri, val title: String, val fileName: String)

sealed interface SplitState {
    /** [problem] is why the last file couldn't be split, if it couldn't. */
    data class Idle(val problem: String? = null) : SplitState

    /** [progress] is null while there is no telling. */
    data class Working(val title: String, val step: String, val progress: Float?) : SplitState

    /** [picked] is what to save. [notice] is how saving went. */
    data class Found(
        val source: SplitSource,
        val sections: List<Section>,
        val picked: Set<Section> = sections.filter { it.kind != SoundKind.MUSIC }.toSet(),
        val notice: String? = null,
    ) : SplitState
}

/**
 * Finds the singing and the talking in an audio file, on the phone itself, and saves the
 * sections the user picks. Call it from the main thread.
 */
class SplitTool(private val context: Context, private val library: RecordingLibrary) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val folder = File(context.filesDir, "tools/${SoundModel.NAME}")
    private val model = FileSetDownload(folder, SoundModel.FILES)
    private var job: Job? = null

    val downloadBytes = model.totalBytes

    private val _state = MutableStateFlow<SplitState>(SplitState.Idle())
    val state: StateFlow<SplitState> = _state

    /** Goes up whenever files have been added to the library. */
    private val _saves = MutableStateFlow(0)
    val saves: StateFlow<Int> = _saves

    fun find(source: SplitSource) = work(SplitState.Idle()) { job ->
        fun show(step: String, progress: Float?) {
            if (job.isActive) _state.value = SplitState.Working(source.title, step, progress)
        }
        show("Opening…", null)
        val sections = withContext(Dispatchers.IO) {
            checkFormat(source.uri)
            model.run { bytes ->
                if (bytes < model.totalBytes) show("Downloading the model…", bytes.toFloat() / model.totalBytes)
                job.isActive
            }
            job.ensureActive()
            show("Listening for singing and talking…", null)
            analyse(source.uri, job) { show("Listening for singing and talking…", it) }
        }
        SplitState.Found(source, sections)
    }

    fun pick(found: SplitState.Found, sections: Set<Section>) {
        if (_state.value == found) _state.value = found.copy(picked = sections)
    }

    fun save(found: SplitState.Found) = work(found) { job ->
        val sections = found.sections.filter { it in found.picked }
        _state.value = SplitState.Working(found.source.title, "Saving…", null)
        val folder = SplitNames.folder(found.source.fileName)
        withContext(Dispatchers.IO) { export(found, sections, folder, job) }
        val files = if (sections.size == 1) "1 file" else "${sections.size} files"
        found.copy(notice = "Saved $files to ${RecordingLibrary.ROOT}/$folder. They are in the Recordings tab too.")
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
                // Android's decoders and storage also throw unchecked exceptions.
                failed(before, e)
            } catch (e: LinkageError) {
                failed(before, e)
            }
            _saves.value++
        }
    }

    private fun failed(before: SplitState, e: Throwable): SplitState {
        val problem = "That didn't work: ${e.message ?: e.javaClass.simpleName}"
        return if (before is SplitState.Found) before.copy(notice = problem) else SplitState.Idle(problem)
    }

    /** Better to hear it now than after minutes of listening. */
    private fun checkFormat(uri: Uri) {
        val mime = open(uri).let { (extractor, format) -> extractor.release(); format.mime }
        if (mime != MP3 && mime != AAC) throw IOException("only MP3 and M4A (AAC) files can be split")
    }

    private fun open(uri: Uri): Pair<MediaExtractor, MediaFormat> {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, uri, null)
            for (track in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(track)
                if (!format.mime.startsWith("audio/")) continue
                extractor.selectTrack(track)
                return extractor to format
            }
        } catch (e: Exception) {
            extractor.release()
            throw e
        }
        extractor.release()
        throw IOException("there is no audio in that file")
    }

    private val MediaFormat.mime get() = getString(MediaFormat.KEY_MIME).orEmpty()

    private fun analyse(uri: Uri, job: Job, onProgress: (Float) -> Unit): List<Section> {
        val tagger = AudioTagging(
            config = AudioTaggingConfig(
                model = AudioTaggingModelConfig(ced = File(folder, SoundModel.MODEL).path, numThreads = 2),
                labels = File(folder, SoundModel.LABELS).path,
                topK = SoundModel.SOUNDS,
            ),
        )
        try {
            val windows = SoundWindows { samples, rate ->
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
            decode(uri, job, windows, onProgress)
            return windows.sections()
        } finally {
            tagger.release()
        }
    }

    private fun decode(uri: Uri, job: Job, windows: SoundWindows, onProgress: (Float) -> Unit) {
        val (extractor, format) = open(uri)
        var codec: MediaCodec? = null
        try {
            val totalMs = if (format.containsKey(MediaFormat.KEY_DURATION)) {
                format.getLong(MediaFormat.KEY_DURATION) / 1_000
            } else {
                0
            }
            codec = MediaCodec.createDecoderByType(format.mime)
            codec.configure(format, null, null, 0)
            codec.start()
            val info = MediaCodec.BufferInfo()
            var samples = ShortArray(0)
            var isInputDone = false
            while (true) {
                job.ensureActive()
                if (!isInputDone) {
                    val index = codec.dequeueInputBuffer(WAIT_US)
                    if (index >= 0) {
                        val size = extractor.readSampleData(codec.getInputBuffer(index)!!, 0)
                        isInputDone = size < 0
                        codec.queueInputBuffer(
                            index, 0, size.coerceAtLeast(0), extractor.sampleTime.coerceAtLeast(0),
                            if (isInputDone) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0,
                        )
                        extractor.advance()
                    }
                }
                val index = codec.dequeueOutputBuffer(info, WAIT_US)
                if (index < 0) continue
                val output = codec.getOutputFormat(index)
                val pcm = codec.getOutputBuffer(index)!!
                    .order(ByteOrder.nativeOrder()).asShortBuffer()
                val count = info.size / 2
                if (samples.size < count) samples = ShortArray(count)
                pcm.get(samples, 0, count)
                codec.releaseOutputBuffer(index, false)
                if (count > 0) {
                    checkEncoding(output)
                    windows.add(
                        samples, count, output.getInteger(MediaFormat.KEY_SAMPLE_RATE),
                        output.getInteger(MediaFormat.KEY_CHANNEL_COUNT),
                    )
                    if (totalMs > 0) onProgress((windows.durationMs.toFloat() / totalMs).coerceAtMost(1f))
                }
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
            }
        } finally {
            codec?.release()
            extractor.release()
        }
    }

    private fun checkEncoding(format: MediaFormat) {
        if (format.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
            format.getInteger(MediaFormat.KEY_PCM_ENCODING) != AudioFormat.ENCODING_PCM_16BIT
        ) {
            throw IOException("this phone decodes the file in a way the app can't use")
        }
    }

    /** Written to private storage first, so that nothing half-finished shows up in Music. */
    private fun export(found: SplitState.Found, sections: List<Section>, folder: String, job: Job) {
        val temporary = File(context.cacheDir, "split")
        temporary.deleteRecursively()
        if (!temporary.mkdirs()) throw IOException("storage unavailable")
        try {
            val uri = found.source.uri
            val size = context.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: 0
            // One copy here and one in Music.
            if (context.cacheDir.usableSpace < size * 2 + SPARE_BYTES) {
                throw IOException("there isn't enough free storage")
            }
            val (extractor, format) = open(uri)
            val isMp3 = format.mime == MP3
            fun file(section: Section) = File(
                temporary,
                SplitNames.file(found.sections.indexOf(section) + 1, section, if (isMp3) "mp3" else "m4a"),
            )
            try {
                if (isMp3) {
                    val input = context.contentResolver.openInputStream(uri)
                        ?: throw IOException("the file can't be opened any more")
                    val parts = sections.map { section ->
                        Mp3Part(section.startMs, section.endMs) { file(section).outputStream().buffered() }
                    }
                    input.use { Mp3Cutter.cut(it, parts) { job.isActive } }
                } else {
                    sections.forEach { copy(extractor, format, it, file(it), job) }
                }
            } finally {
                extractor.release()
            }
            for (section in sections) {
                job.ensureActive()
                library.add(file(section), folder, if (isMp3) "audio/mpeg" else "audio/mp4")
                file(section).delete()
            }
        } finally {
            temporary.deleteRecursively()
        }
    }

    /** Copies one section of an M4A file as it is. */
    @SuppressLint("WrongConstant") // The extractor and the muxer use the same flag for key frames.
    private fun copy(
        extractor: MediaExtractor, format: MediaFormat, section: Section, target: File, job: Job,
    ) {
        val muxer = MediaMuxer(target.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            val track = muxer.addTrack(format)
            muxer.start()
            val buffer = ByteBuffer.allocateDirect(256 * 1024)
            val info = MediaCodec.BufferInfo()
            extractor.seekTo(section.startMs * 1_000, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val first = extractor.sampleTime
            while (extractor.sampleTime in 0 until section.endMs * 1_000) {
                job.ensureActive()
                val size = extractor.readSampleData(buffer, 0)
                if (size < 0) break
                info.set(0, size, extractor.sampleTime - first, MediaCodec.BUFFER_FLAG_KEY_FRAME)
                muxer.writeSampleData(track, buffer, info)
                extractor.advance()
            }
            muxer.stop()
        } finally {
            muxer.release()
        }
    }

    private companion object {
        const val MP3 = MediaFormat.MIMETYPE_AUDIO_MPEG
        const val AAC = MediaFormat.MIMETYPE_AUDIO_AAC
        const val WAIT_US = 5_000L
        const val SPARE_BYTES = 100L * 1024 * 1024
    }
}
