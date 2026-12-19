package com.music.bitchord.playback

import kotlin.math.pow

/**
 * The manual tab's starting points, one gain per centre in
 * [EqLayout.MANUAL_BANDS_HZ].
 *
 * Written for this equaliser rather than copied from anyone else's: the seven
 * centres here are not the ten a desktop EQ uses, and the two ends are shelves
 * rather than bells ([FilterKind]), so a borrowed table would not describe the
 * same curve even with the numbers transcribed correctly. They are deliberately
 * modest — nothing reaches the ±12 dB the sliders allow, because a preset is a
 * place to start from and every decibel of boost costs headroom, half of it
 * taken back by [EqCurve.preampDb] and the rest left to [PeakLimiter].
 *
 * [CUSTOM] carries no gains. It is what the tab reports once a slider has been
 * moved, so the row stops naming a preset the bands no longer match.
 */
enum class EqualizerPreset(vararg val bandsDb: Float) {
    FLAT(0f, 0f, 0f, 0f, 0f, 0f, 0f),
    HARMAN_TARGET_IEM(4f, 2.5f, 0.5f, -1f, 1f, 2f, 1.5f),
    STUDIO_MASTER(0.5f, 0.5f, 0f, 1f, 1f, 0.5f, 0.5f),
    ACOUSTIC_PURE(1.5f, 1f, 0f, 1f, 1.5f, 1f, 0.5f),
    VOCAL_PODCAST_CLARITY(-4f, -2f, 1f, 4f, 3f, 1f, -1f),
    LATE_NIGHT_LOW_VOLUME(3f, 2f, 0f, 1f, 0f, -1f, -2f),
    ACOUSTIC(3f, 1.5f, 0f, 1.5f, 2.5f, 2f, 1f),
    BASS_BOOST(6f, 4f, 1.5f, 0f, 0f, 0f, 0f),
    BASS_CUT(-6f, -4f, -1.5f, 0f, 0f, 0f, 0f),
    VOCAL(-3f, -1.5f, 1f, 3.5f, 3f, 1f, -1f),
    TREBLE_BOOST(0f, 0f, 0f, 0f, 1.5f, 3.5f, 5f),
    TREBLE_CUT(0f, 0f, 0f, 0f, -1.5f, -3.5f, -5f),
    SUB_BASS_PUNCH(7f, 4f, 0.5f, 0f, 0f, 0.5f, 0f),
    AIRY_TREBLE(0f, -0.5f, 0f, 0.5f, 1.5f, 3f, 4f),
    LOUDNESS_CONTOUR(5f, 3f, 0f, -1f, 0f, 2f, 4f),
    LOUDNESS(6f, 3.5f, 0f, -1.5f, -1f, 2f, 5f),
    SPOKEN_WORD(-5f, -2.5f, 1.5f, 4f, 3.5f, 1.5f, -2f),
    ELECTRONIC(5f, 3f, -1f, 0f, 1f, 3f, 4f),
    ROCK(4f, 2.5f, -1f, -1.5f, 1f, 3f, 3.5f),
    HIP_HOP(6f, 4f, 0.5f, -1f, 0.5f, 2f, 2.5f),
    PUNJABI_HIP_HOP(6f, 4f, 1f, 0f, 1f, 2f, 2f),
    EDM_CLUB_BASS(6f, 4.5f, 1f, -1f, 0.5f, 2.5f, 3.5f),
    JAZZ(3f, 1.5f, 0f, 1f, 1.5f, 2f, 2.5f),
    CLASSICAL(3f, 2f, 0f, 0f, 1f, 2.5f, 3f),
    SMALL_SPEAKERS(5f, 4f, 2f, 0.5f, 0f, -1f, -2f),
    LATE_NIGHT(3f, 1f, 0f, 1.5f, 1f, -1f, -3f),
    DEEP_BASS_PUNCH(6.5f, 4.5f, 1.5f, 0f, 0.5f, 1.5f, 2f),
    LIVE_CONCERT_3D(4f, 2.5f, 0f, 1.5f, 3f, 4.5f, 5f),
    VOCAL_CLARITY(-2f, -1f, 1.5f, 4f, 3.5f, 2f, 1f),
    ELECTRONIC_PANNING(5.5f, 3.5f, -1f, 1f, 2.5f, 4f, 5.5f),
    POP_BOLLYWOOD(4f, 2.5f, 0f, 1f, 2f, 2.5f, 3f),
    LO_FI_CHILL(2.5f, 1.5f, 0f, -1.5f, -0.5f, 1f, -1f),
    GHAZAL_SUFI(2f, 1f, 0f, 2.5f, 3f, 1.5f, 0f),
    WARM_ANALOG_VINYL(3f, 2f, 0.5f, -0.5f, -1f, -1f, -2f),
    TREBLE_REDUCE(0f, 0f, 0f, -0.5f, -2f, -4f, -5f),
    CUSTOM,
    ;

    val bands: List<Float> get() = bandsDb.toList()

    val displayName: String
        get() = when (this) {
            FLAT -> "Flat (Reference)"
            HARMAN_TARGET_IEM -> "Harman Target (IEM)"
            STUDIO_MASTER -> "Studio Master"
            ACOUSTIC_PURE -> "Acoustic Pure"
            VOCAL_PODCAST_CLARITY -> "Vocal & Podcast Clarity"
            LATE_NIGHT_LOW_VOLUME -> "Late Night (Low Volume)"
            POP_BOLLYWOOD -> "Pop & Bollywood"
            PUNJABI_HIP_HOP -> "Punjabi & Hip-Hop"
            EDM_CLUB_BASS -> "EDM & Club Bass"
            ROCK -> "Rock & Metal"
            CLASSICAL -> "Classical & Orchestral"
            JAZZ -> "Jazz & Soul"
            LO_FI_CHILL -> "Lo-Fi & Chill"
            GHAZAL_SUFI -> "Ghazal & Sufi"
            SUB_BASS_PUNCH -> "Sub-Bass Punch"
            BASS_BOOST -> "Bass Boost"
            AIRY_TREBLE -> "Airy Treble"
            WARM_ANALOG_VINYL -> "Warm Analog Vinyl"
            LOUDNESS_CONTOUR -> "Loudness Contour"
            TREBLE_REDUCE -> "Treble Reduce"
            CUSTOM -> "Custom"
            else -> name.lowercase().replace('_', ' ').replaceFirstChar { it.uppercase() }
        }

    val category: String
        get() = when (this) {
            FLAT, HARMAN_TARGET_IEM, STUDIO_MASTER, ACOUSTIC_PURE,
            VOCAL_PODCAST_CLARITY, LATE_NIGHT_LOW_VOLUME,
            VOCAL, VOCAL_CLARITY, SPOKEN_WORD -> "Reference & Audiophile"
            POP_BOLLYWOOD, PUNJABI_HIP_HOP, EDM_CLUB_BASS, ROCK, HIP_HOP,
            ELECTRONIC, CLASSICAL, JAZZ, LO_FI_CHILL, GHAZAL_SUFI,
            LIVE_CONCERT_3D, ELECTRONIC_PANNING -> "Genre Tunings"
            SUB_BASS_PUNCH, BASS_BOOST, DEEP_BASS_PUNCH, BASS_CUT,
            AIRY_TREBLE, TREBLE_BOOST, TREBLE_CUT, TREBLE_REDUCE,
            LOUDNESS_CONTOUR, LOUDNESS, WARM_ANALOG_VINYL, SMALL_SPEAKERS,
            ACOUSTIC, LATE_NIGHT -> "Acoustic Profiles"
            CUSTOM -> "Custom"
        }

    companion object {
        /**
         * The preset whose curve these bands are, or [CUSTOM] if they are
         * nobody's. Lets a restored backup name what it restored, and lets a
         * slider dragged back to where it started stop saying "Custom".
         */
        fun matching(bandsDb: List<Float>): EqualizerPreset = entries.firstOrNull { preset ->
            preset != CUSTOM && preset.bandsDb.size == bandsDb.size &&
                preset.bandsDb.indices.all { kotlin.math.abs(preset.bandsDb[it] - bandsDb[it]) < 0.05f }
        } ?: CUSTOM
    }

}

/** Log-spaced frequency-response samples for the Equalizer's live visualizer. */
fun responseCurveDb(curve: EqCurve, userPreampDb: Float = 0f, points: Int = 49): List<Float> {
    require(points >= 2)
    val frequencies = List(points) { point ->
        val fraction = point.toDouble() / (points - 1)
        (20.0 * (1_000.0).pow(fraction)).toFloat()
    }
    return responseCurveDbAt(curve, userPreampDb, frequencies)
}

/**
 * Response samples at caller-chosen frequencies. The PEQ graph passes its
 * log grid plus every enabled band's exact centre and Q-scaled neighbours,
 * so a narrow high-Q peak renders at its true height instead of falling
 * between grid points.
 */
fun responseCurveDbAt(
    curve: EqCurve,
    userPreampDb: Float,
    frequenciesHz: List<Float>,
): List<Float> = frequenciesHz.map { hz ->
    var response = curve.preampDb + userPreampDb
    for (slot in 0 until curve.bandCount) {
        if (!curve.enabled.getOrElse(slot) { true }) continue
        response += sectionGainDb(
            curve.kinds.getOrElse(slot) { FilterKind.BELL },
            curve.frequenciesHz.getOrElse(slot) { 1_000f },
            curve.gainsDb[slot],
            curve.qs.getOrElse(slot) { 0.707f },
            hz,
        )
    }
    response
}
