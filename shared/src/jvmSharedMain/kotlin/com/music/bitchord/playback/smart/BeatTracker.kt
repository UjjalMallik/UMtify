package com.music.bitchord.playback.smart

/**
 * Beat/downbeat tracking seam for Automix.
 *
 * This used to wrap an on-device ML model, but the model was never actually
 * reachable: its native spectrogram front end had no loader installed, so
 * every call resolved to "unavailable" while the model weights and the
 * inference runtime shipped in the APK. Both were removed (Phase 4 of the
 * 2026-12-15 audio audit); Automix transitions are planned from the
 * heuristic analysis in [TrackAnalyzer] / the transition policy instead,
 * which is what was already happening in practice.
 *
 * The type is kept so callers keep one obvious place to ask for a beat
 * grid: [track] always returns null (no grid evidence) until a real,
 * wired-up tracker exists.
 */
class BeatTracker {

    /** A tracked grid on the analysed audio's own timeline, in seconds. */
    data class Grid(
        val beats: List<Double>,
        val downbeats: List<Double>,
        val bpm: Double,
        val beatInterval: Double,
        val firstBeat: Double,
        val beatConfidence: Double,
    )

    /** No model is installed; always returns null (no grid evidence). */
    fun track(pcm: FloatArray, offsetSeconds: Double = 0.0): Grid? = null

    /** Nothing to release. */
    fun release() = Unit

    companion object {
        /**
         * Analysis window length, in seconds, the head/tail region passes
         * decode. Kept at the former model's window so region sizing (and
         * therefore decode cost) is unchanged.
         */
        const val WINDOW_SECONDS = (1500 - 2 * 6) / 50.0
    }
}
