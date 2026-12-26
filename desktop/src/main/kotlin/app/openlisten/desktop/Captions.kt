package app.openlisten.desktop

import app.openlisten.core.FileSetDownload
import app.openlisten.core.SpeechModel
import app.openlisten.core.Transcript
import com.k2fsa.sherpa.onnx.EndpointConfig
import com.k2fsa.sherpa.onnx.EndpointRule
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import java.io.File
import java.io.IOException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
 * Turns whatever is playing into English text on this computer. The speech model is
 * downloaded once, when the user first asks for captions.
 *
 * Call everything except [hear] and [gap] from the main thread.
 */
class Captions(private val scope: CoroutineScope) {
    private val settings = Settings(Folders.settings("captions"))
    private val folder = File(Folders.data, "captions/${SpeechModel.NAME}")
    private val files = FileSetDownload(folder, SpeechModel.FILES)
    private var download: Job? = null

    val downloadBytes = files.totalBytes

    private val _model = MutableStateFlow(
        if (files.isComplete) CaptionModel.Ready else CaptionModel.Missing(),
    )
    val model: StateFlow<CaptionModel> = _model

    private val _enabled = MutableStateFlow(settings.isOn(ENABLED, false))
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
        settings.set(ENABLED, on.toString())
        if (!on) cancelDownload()
        update()
    }

    /** Captions only use the processor while something is playing and the window is open. */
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
                    folder.parentFile.mkdirs()
                    if (folder.parentFile.usableSpace < files.totalBytes + SPARE_BYTES) {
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

    /** Takes a copy of audio that is about to be played. Runs on the player's own thread. */
    fun hear(pcm: Pcm) {
        val worker = worker ?: return
        val mono = FloatArray(pcm.length / pcm.channels) { frame ->
            var sum = 0
            repeat(pcm.channels) { sum += pcm.samples[frame * pcm.channels + it] }
            sum / (pcm.channels * 32768f)
        }
        worker.offer(Audio(mono, pcm.rate))
    }

    /** The audio is about to jump or start again. */
    fun gap() {
        worker?.offer(Gap)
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

        init {
            isDaemon = true
        }

        fun finish() {
            isFinished = true
        }

        /** Never blocks the player. A computer that can't keep up skips ahead instead. */
        fun offer(input: Input) {
            if (queue.offer(input)) return
            queue.clear()
            queue.offer(Gap)
            queue.offer(input)
            if (!isFinished) _problem.value = "This computer is too slow to caption everything"
        }

        override fun run() {
            val recognizer = try {
                OnlineRecognizer(config(folder))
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

        /** At least 10 seconds of MP3 frames. */
        const val QUEUE_SIZE = 400

        fun config(folder: File): OnlineRecognizerConfig = OnlineRecognizerConfig.builder()
            .setOnlineModelConfig(
                OnlineModelConfig.builder()
                    .setTransducer(
                        OnlineTransducerModelConfig.builder()
                            .setEncoder(File(folder, "encoder.onnx").path)
                            .setDecoder(File(folder, "decoder.onnx").path)
                            .setJoiner(File(folder, "joiner.onnx").path)
                            .build(),
                    )
                    .setTokens(File(folder, "tokens.txt").path)
                    .setNumThreads(2)
                    .setDebug(false)
                    .build(),
            )
            // Segments only end at pauses. A length limit would cut words in half.
            .setEndpointConfig(
                EndpointConfig.builder()
                    .setRule1(rule(false, 2.4f, 0f))
                    .setRule2(rule(true, 1.2f, 0f))
                    .setRule3(rule(false, 0f, 600f))
                    .build(),
            )
            .setEnableEndpoint(true)
            .build()

        fun rule(mustHaveSpeech: Boolean, silence: Float, length: Float): EndpointRule =
            EndpointRule.builder()
                .setMustContainNonSilence(mustHaveSpeech)
                .setMinTrailingSilence(silence)
                .setMinUtteranceLength(length)
                .build()
    }
}
