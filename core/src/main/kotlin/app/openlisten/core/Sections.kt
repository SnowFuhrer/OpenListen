package app.openlisten.core

enum class SoundKind { SINGING, TALKING, MUSIC }

data class Section(val kind: SoundKind, val startMs: Long, val endMs: Long) {
    val durationMs: Long get() = endMs - startMs
}

/** Turns the model's scores for each few seconds of audio into sections of one kind each. */
object Sections {
    /** The model hears this much at a time, and starts again every [STEP_MS]. */
    const val WINDOW_MS = 5_000L
    const val STEP_MS = 2_000L

    private const val MIN_SECTION_MS = 10_000L

    /** Interruptions up to this long don't split a section, such as an "amen" during a song. */
    private const val MAX_INTERRUPTION_MS = 8_000L

    /** Songs are often only separated by a pause, so silence splits singing sooner. */
    private const val MAX_PAUSE_IN_SONG_MS = 4_000L

    /** Longer music before or after singing is a piece of its own, not an introduction. */
    private const val MAX_INTRO_MS = 45_000L

    /** Extra audio at both ends, so that no first or last word is cut off. */
    private const val MARGIN_MS = 1_000L

    /** [scores] are in order, one for every [STEP_MS]. */
    fun find(scores: List<SoundModel.Scores>, durationMs: Long): List<Section> {
        if (scores.isEmpty()) return emptyList()
        val kinds = joinInterrupted(scores.map(::kindOf))
        val runs = joinIntros(runs(kinds))
            .filter { it.kind != null && (it.end - it.start) * STEP_MS >= MIN_SECTION_MS }
        return joinTalking(runs).map { run ->
            // Each answer counts for the middle of its window, except at the ends of the file.
            val start = if (run.start == 0) 0 else run.start * STEP_MS + OFFSET_MS - MARGIN_MS
            val end = if (run.end == kinds.size) durationMs else run.end * STEP_MS + OFFSET_MS + MARGIN_MS
            Section(run.kind!!, start.coerceAtLeast(0), end.coerceAtMost(durationMs))
        }
    }

    private const val OFFSET_MS = (WINDOW_MS - STEP_MS) / 2

    /** People singing also sound a little like talking, so the two are compared. */
    private fun kindOf(score: SoundModel.Scores): SoundKind? = when {
        score.singing > maxOf(score.talking, 0.15f) -> SoundKind.SINGING
        score.talking > 0.2f -> SoundKind.TALKING
        score.music > 0.2f -> SoundKind.MUSIC
        else -> null
    }

    private class Run(val kind: SoundKind?, val start: Int, val end: Int)

    private fun runs(kinds: List<SoundKind?>): List<Run> {
        val runs = mutableListOf<Run>()
        var start = 0
        for (i in 1..kinds.size) {
            if (i < kinds.size && kinds[i] == kinds[start]) continue
            runs += Run(kinds[start], start, i)
            start = i
        }
        return runs
    }

    /** The shortest interruptions go first, so that many of them can't hide a section. */
    private fun joinInterrupted(kinds: List<SoundKind?>): List<SoundKind?> {
        val result = kinds.toMutableList()
        for (length in 1..(MAX_INTERRUPTION_MS / STEP_MS).toInt()) {
            var start = 0
            while (start < result.size) {
                var end = start + 1
                while (end < result.size && result[end] == result[start]) end++
                val around = result.getOrNull(start - 1)
                val isNewSong = around == SoundKind.SINGING && result[start] == null &&
                    length * STEP_MS > MAX_PAUSE_IN_SONG_MS
                if (end - start <= length && !isNewSong && around != null && result.getOrNull(end) == around) {
                    for (i in start until end) result[i] = around
                    // The longer section starts where the one before this did.
                    while (end < result.size && result[end] == around) end++
                }
                start = end
            }
        }
        return result
    }

    /** Several short sounds in a row, such as coughs and silence, don't split talking either. */
    private fun joinTalking(runs: List<Run>): List<Run> = runs.fold(mutableListOf()) { joined, run ->
        val last = joined.lastOrNull()
        if (last?.kind == SoundKind.TALKING && run.kind == SoundKind.TALKING &&
            (run.start - last.end) * STEP_MS <= MAX_INTERRUPTION_MS
        ) {
            joined[joined.size - 1] = Run(run.kind, last.start, run.end)
        } else {
            joined += run
        }
        joined
    }

    /** Instruments right before, between and after singing belong to the song. */
    private fun joinIntros(runs: List<Run>): List<Run> {
        val relabelled = runs.mapIndexed { i, run ->
            val isShort = (run.end - run.start) * STEP_MS <= MAX_INTRO_MS
            val isBesideSinging = listOf(i - 1, i + 1).any { runs.getOrNull(it)?.kind == SoundKind.SINGING }
            if (run.kind == SoundKind.MUSIC && isShort && isBesideSinging) {
                Run(SoundKind.SINGING, run.start, run.end)
            } else {
                run
            }
        }
        return relabelled.fold(mutableListOf()) { joined, run ->
            val last = joined.lastOrNull()
            if (last != null && last.kind == run.kind) joined[joined.size - 1] = Run(run.kind, last.start, run.end)
            else joined += run
            joined
        }
    }
}
