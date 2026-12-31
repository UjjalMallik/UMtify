package com.music.bitchord.playback

/**
 * Decoder-pressure gate for the lossless-upgrade audition.
 *
 * The audition is a third concurrent decoder: the active
 * player, the crossfade spare, and the silent audition player,
 * with the automix analyzer's codec possibly decoding beside
 * them. On a vendor-decoder device that stack is a plausible
 * hang/crash shape seconds into Wi-Fi playback. The audition
 * therefore waits for a stable moment — no crossfade in
 * flight, no analyzer decode running, active player ready —
 * but only up to a bounded wait: lossless must still arrive
 * whenever a healthy source can supply it, so a busy decoder
 * stack delays the proof, it never vetoes the upgrade.
 *
 * Pure policy so the boundary is unit-testable.
 */
internal object AuditionGate {
    /** Longest the audition waits for a stable decoder stack. */
    const val MAX_WAIT_MS: Long = 4_000L

    /** Poll step while waiting. */
    const val POLL_MS: Long = 250L

    fun shouldDefer(
        crossfadeTransitioning: Boolean,
        analyzerRunning: Boolean,
        activePlayerReady: Boolean,
        waitedMs: Long,
        maxWaitMs: Long = MAX_WAIT_MS,
    ): Boolean {
        if (waitedMs >= maxWaitMs) return false
        return crossfadeTransitioning ||
            analyzerRunning ||
            !activePlayerReady
    }
}
