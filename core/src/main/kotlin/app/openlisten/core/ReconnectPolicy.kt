package app.openlisten.core

/**
 * Decides what to do after the audio drops.
 *
 * As in the bot, the stream only counts as finished once it has been reported
 * offline for the whole grace period. A failed check resets that timer, so a
 * network outage is not mistaken for the end of a service.
 */
class ReconnectPolicy(
    private val offlineGraceMs: Long = 140_000,
    private val giveUpAfterMs: Long = 30 * 60_000,
) {
    sealed interface Decision {
        data class RetryIn(val delayMs: Long) : Decision
        data object GiveUp : Decision
    }

    private var attempts = 0
    private var droppedAt: Long? = null
    private var offlineSince: Long? = null

    /** Call once audio is playing again. */
    fun onHealthy() {
        onAudio()
        offlineSince = null
    }

    /**
     * Call when audio arrives, if [isOver] is also being called regularly. The server can
     * send silence for a stream that is offline, so audio alone doesn't prove it is live.
     */
    fun onAudio() {
        attempts = 0
        droppedAt = null
    }

    /** Whether the stream has now been reported offline for the whole grace period. */
    fun isOver(status: StreamStatus, nowMs: Long): Boolean {
        val since = if (status is StreamStatus.Offline) offlineSince ?: nowMs else null
        offlineSince = since
        return since != null && nowMs - since >= offlineGraceMs
    }

    fun onDropped(status: StreamStatus, nowMs: Long): Decision {
        val dropped = droppedAt ?: nowMs.also { droppedAt = it }
        if (isOver(status, nowMs) || nowMs - dropped >= giveUpAfterMs) return Decision.GiveUp
        val delay = (1_000L shl attempts.coerceAtMost(5)).coerceAtMost(30_000)
        attempts++
        return Decision.RetryIn(delay)
    }
}
