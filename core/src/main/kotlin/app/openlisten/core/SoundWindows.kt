package app.openlisten.core

/**
 * Collects decoded audio into the overlapping windows that [Sections] is based on.
 * [score] gets the samples of one window, which it must not keep, and their sample rate.
 */
class SoundWindows(private val score: (FloatArray, Int) -> SoundModel.Scores) {
    private val scores = mutableListOf<SoundModel.Scores>()
    private var window = FloatArray(0)
    private var filled = 0
    private var rate = 0
    private var seconds = 0.0

    /** How much audio has been added. */
    val durationMs: Long get() = (seconds * 1_000).toLong()

    /** Takes [length] interleaved 16-bit samples. */
    fun add(samples: ShortArray, length: Int, rate: Int, channels: Int) {
        if (rate != this.rate) resize(rate)
        val step = (Sections.STEP_MS * rate / 1_000).toInt()
        for (frame in 0 until length / channels) {
            var sum = 0
            for (channel in 0 until channels) sum += samples[frame * channels + channel]
            window[filled++] = sum / (channels * 32768f)
            if (filled == window.size) {
                scores += score(window, rate)
                window.copyInto(window, 0, step, window.size)
                filled = window.size - step
            }
        }
        seconds += (length / channels).toDouble() / rate
    }

    /** A recording can change its rate along the way if the stream did. */
    private fun resize(newRate: Int) {
        val old = window
        val oldRate = rate
        rate = newRate
        window = FloatArray((Sections.WINDOW_MS * newRate / 1_000).toInt())
        if (oldRate == 0) return
        // Roughly converted, so that the windows after it keep their place in time.
        filled = (filled.toLong() * newRate / oldRate).toInt().coerceAtMost(window.size - 1)
        for (i in 0 until filled) window[i] = old[(i.toLong() * oldRate / newRate).toInt()]
    }

    fun sections(): List<Section> = Sections.find(scores, durationMs)
}
