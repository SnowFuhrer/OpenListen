package app.openlisten

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import app.openlisten.core.FileSetDownload
import app.openlisten.core.RemoteFile
import app.openlisten.core.Transcript
import com.k2fsa.sherpa.onnx.EndpointConfig
import com.k2fsa.sherpa.onnx.EndpointRule
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import dalvik.system.BaseDexClassLoader
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface CaptionModel {
    /** [problem] is why the last download failed, if it did. */
    data class Missing(val problem: String? = null) : CaptionModel
    data class Downloading(val bytes: Long) : CaptionModel
    data object Ready : CaptionModel
}

/**
 * Turns whatever is playing into English text on the phone itself. The speech model is
 * downloaded once, when the user first asks for captions.
 *
 * Call everything except [tap] from the main thread.
 */
class Captions(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val prefs = context.getSharedPreferences("captions", Context.MODE_PRIVATE)
    private val folder = File(context.filesDir, "captions/$MODEL")
    private val files = FileSetDownload(folder, MODEL_FILES)
    private var download: Job? = null

    /** False on phones that the APK has no recogniser for. */
    val isSupported =
        (context.classLoader as? BaseDexClassLoader)?.findLibrary("sherpa-onnx-jni") != null

    val downloadBytes = files.totalBytes

    private val _model = MutableStateFlow(
        if (files.isComplete) CaptionModel.Ready else CaptionModel.Missing(),
    )
    val model: StateFlow<CaptionModel> = _model

    private val _enabled = MutableStateFlow(isSupported && prefs.getBoolean(ENABLED, false))
    val enabled: StateFlow<Boolean> = _enabled

    private val _text = MutableStateFlow("")
    val text: StateFlow<String> = _text

    /** Set if the recogniser couldn't start, or can't keep up. */
    private val _problem = MutableStateFlow<String?>(null)
    val problem: StateFlow<String?> = _problem

    @Volatile
    private var worker: Worker? = null
    private var isVisible = false

    fun setEnabled(on: Boolean) {
        _enabled.value = on
        prefs.edit().putBoolean(ENABLED, on).apply()
        if (!on) cancelDownload()
        update()
    }

    /** Captions only use the battery while someone can see them. */
    fun setVisible(visible: Boolean) {
        isVisible = visible
        update()
    }

    fun clear() {
        worker?.offer(Clear)
        _text.value = ""
    }

    fun startDownload() {
        if (_model.value == CaptionModel.Ready || download?.isActive == true) return
        _model.value = CaptionModel.Downloading(0)
        download = scope.launch {
            val job = coroutineContext
            _model.value = try {
                val finished = withContext(Dispatchers.IO) {
                    if (context.filesDir.usableSpace < files.totalBytes + SPARE_BYTES) {
                        throw IOException("there isn't enough free storage")
                    }
                    files.run { bytes ->
                        if (job.isActive) _model.value = CaptionModel.Downloading(bytes)
                        job.isActive
                    }
                }
                if (finished) CaptionModel.Ready else CaptionModel.Missing()
            } catch (e: IOException) {
                CaptionModel.Missing(e.message ?: e.javaClass.simpleName)
            }
            update()
        }
    }

    private fun cancelDownload() {
        val running = download?.takeIf { it.isActive } ?: return
        running.cancel()
        // The next download must not share its files with one that is still winding down.
        download = scope.launch {
            running.join()
            _model.value = CaptionModel.Missing()
        }
    }

    fun deleteModel() {
        setEnabled(false)
        _model.value = CaptionModel.Missing()
        // A recogniser that is still closing has already loaded the files into memory.
        scope.launch(Dispatchers.IO) { files.delete() }
    }

    private fun update() {
        val wanted = _enabled.value && isVisible && _model.value == CaptionModel.Ready
        val current = worker
        if (wanted && current == null) {
            _problem.value = null
            worker = Worker().also { it.start() }
        } else if (!wanted && current != null) {
            worker = null
            current.finish()
        }
    }

    /** Gets a copy of the audio just before it is played. Runs on the player's own thread. */
    @OptIn(UnstableApi::class)
    val tap = object : TeeAudioProcessor.AudioBufferSink {
        private var rate = 0
        private var channels = 0
        private var encoding = C.ENCODING_INVALID

        override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) {
            rate = sampleRateHz
            channels = channelCount
            this.encoding = encoding
            worker?.offer(Gap)
        }

        override fun handleBuffer(buffer: ByteBuffer) {
            val worker = worker ?: return
            if (encoding != C.ENCODING_PCM_16BIT || channels < 1) return
            val input = buffer.duplicate().order(ByteOrder.nativeOrder()).asShortBuffer()
            val mono = FloatArray(input.remaining() / channels) {
                var sum = 0
                repeat(channels) { sum += input.get() }
                sum / (channels * 32768f)
            }
            worker.offer(Audio(mono, rate))
        }
    }

    private sealed interface Input
    private class Audio(val samples: FloatArray, val rate: Int) : Input
    private data object Gap : Input
    private data object Clear : Input

    /** Loads the model, then recognises audio until [finish]. */
    private inner class Worker : Thread("captions") {
        private val queue = ArrayBlockingQueue<Input>(QUEUE_SIZE)
        private val transcript = Transcript()

        @Volatile
        private var isFinished = false

        fun finish() {
            isFinished = true
        }

        /** Never blocks the player. A phone that can't keep up skips ahead instead. */
        fun offer(input: Input) {
            if (queue.offer(input)) return
            queue.clear()
            queue.offer(Gap)
            queue.offer(input)
            if (!isFinished) _problem.value = "This phone is too slow to caption everything"
        }

        override fun run() {
            val recognizer = try {
                OnlineRecognizer(config = config(folder))
            } catch (e: Exception) {
                if (!isFinished) _problem.value = "Couldn't start captions: ${e.message}"
                return
            } catch (e: LinkageError) {
                if (!isFinished) _problem.value = "Couldn't start captions: ${e.message}"
                return
            }
            // Whatever queued up while the model loaded has already been heard.
            queue.clear()
            var stream = recognizer.createStream()
            try {
                while (!isFinished) {
                    when (val input = queue.poll(500, TimeUnit.MILLISECONDS) ?: continue) {
                        is Audio -> recognize(recognizer, stream, input)
                        Clear, Gap -> {
                            transcript.settle(recognizer.text(stream))
                            if (input == Clear) transcript.clear() else transcript.gap()
                            // The sample rate may be different from now on.
                            stream.release()
                            stream = recognizer.createStream()
                        }
                    }
                }
            } finally {
                stream.release()
                recognizer.release()
            }
        }

        private fun recognize(recognizer: OnlineRecognizer, stream: OnlineStream, audio: Audio) {
            stream.acceptWaveform(audio.samples, audio.rate)
            if (!recognizer.isReady(stream)) return
            while (recognizer.isReady(stream)) recognizer.decode(stream)
            val segment = recognizer.text(stream)
            if (!isFinished) _text.value = transcript.with(segment)
            if (recognizer.isEndpoint(stream)) {
                transcript.settle(segment)
                recognizer.reset(stream)
            }
        }

        /** Unlike the result's own text, the tokens say whether the first word is a new one. */
        private fun OnlineRecognizer.text(stream: OnlineStream) =
            getResult(stream).tokens.joinToString("")
    }

    private companion object {
        const val ENABLED = "enabled"
        const val SPARE_BYTES = 100L * 1024 * 1024

        /** About 10 seconds of 44.1 kHz MP3 frames. */
        const val QUEUE_SIZE = 400

        // Kroko's English community model, CC BY-SA. See the README.
        const val MODEL = "kroko-en-2025-08-06"
        const val MODEL_URL =
            "https://huggingface.co/csukuangfj/sherpa-onnx-streaming-zipformer-en-kroko-2025-08-06" +
                "/resolve/572aaf4e2e0c603c3fc2a574d096e755a178faa1/"

        fun file(name: String, size: Long, sha256: String) =
            RemoteFile(name, MODEL_URL + name, size, sha256)

        val MODEL_FILES = listOf(
            file(
                "encoder.onnx", 70_092_599,
                "d4881c57449d581e0770fd53fa66c2fdc6cd167d92ece7c715e603defc96d9d4",
            ),
            file(
                "decoder.onnx", 617_488,
                "455ba38466fce8d5a57e7db68a323b684079ca4d9e1dd93a740d9b2429aae3b1",
            ),
            file(
                "joiner.onnx", 336_817,
                "d406f616736350e2a7df3e39398b78eb2fc1a2ca6973a19d3853fa3227e25b52",
            ),
            file(
                "tokens.txt", 6_310,
                "396dbeb5f4858875690716084f54e90d339679d0ba3e6b5b584f3d7589254d2d",
            ),
        )

        fun config(folder: File) = OnlineRecognizerConfig(
            modelConfig = OnlineModelConfig(
                transducer = OnlineTransducerModelConfig(
                    encoder = File(folder, "encoder.onnx").path,
                    decoder = File(folder, "decoder.onnx").path,
                    joiner = File(folder, "joiner.onnx").path,
                ),
                tokens = File(folder, "tokens.txt").path,
                numThreads = 2,
            ),
            // Segments only end at pauses. A length limit would cut words in half.
            endpointConfig = EndpointConfig(
                rule1 = EndpointRule(false, 2.4f, 0f),
                rule2 = EndpointRule(true, 1.2f, 0f),
                rule3 = EndpointRule(false, 0f, 600f),
            ),
            enableEndpoint = true,
        )
    }
}

/** Plays audio as usual, and passes a copy to the captions. */
@OptIn(UnstableApi::class)
class CaptionedRenderers(context: Context, private val captions: Captions) :
    DefaultRenderersFactory(context) {
    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioTrackPlaybackParams: Boolean,
    ): AudioSink = DefaultAudioSink.Builder(context)
        .setEnableFloatOutput(enableFloatOutput)
        .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
        .setAudioProcessors(arrayOf(TeeAudioProcessor(captions.tap)))
        .build()
}
