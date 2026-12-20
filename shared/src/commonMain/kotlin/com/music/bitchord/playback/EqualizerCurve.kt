package com.music.bitchord.playback

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * The shape of one filter in [EqLayout].
 *
 * Shelves rather than bells at the two ends of the manual tab: a bell centred
 * at 60 Hz leaves 40 Hz almost untouched, so "turn the bass up" doesn't turn up
 * the part of the bass people mean. A shelf lifts everything below its corner,
 * which is what the bottom slider is asked for, and the same argument upside
 * down applies to 14 kHz.
 */
enum class FilterKind { BELL, LOW_SHELF, HIGH_SHELF, LOW_PASS, HIGH_PASS, NOTCH }

/** True for shapes that shape the signal even at 0 dB gain (LP/HP/notch). */
val FilterKind.shapesAtZeroGain: Boolean
    get() = this == FilterKind.LOW_PASS || this == FilterKind.HIGH_PASS || this == FilterKind.NOTCH

/** A slot's fixed identity: its shape and where on the spectrum it sits. */
class FilterSlot(val kind: FilterKind, val frequencyHz: Float)

/**
 * Every filter either tab can ask for, in one fixed list.
 *
 * Both tabs drive the *same* ten slots, and a slot the current tab doesn't use
 * is held at 0 dB rather than removed. That costs nothing — a section at 0 dB
 * is skipped outright by [EqualizerProcessor] — and it buys the thing that
 * matters: the set of running filters never changes shape, so switching tab or
 * preset is a gain change like any other and glides silently. Rebuilding the
 * cascade instead would drop filter state on the floor mid-signal, which is a
 * click every time.
 */
object EqLayout {

    /** The seven centres the manual tab puts a slider under. */
    val MANUAL_BANDS_HZ = floatArrayOf(60f, 150f, 400f, 1_000f, 2_500f, 6_000f, 14_000f)

    /**
     * Wide enough to overlap its neighbours — the centres are about 1.3 octaves
     * apart, so a Q near 1 means pushing every slider up lifts the whole band
     * evenly instead of leaving scallops between them.
     */
    const val MANUAL_Q = 1.0f

    /** Slots 0..6: the manual tab. */
    const val MANUAL_FIRST = 0
    const val MANUAL_COUNT = 7

    /** Slots 7..9: the tone pad's tilt pair and its mid contour. */
    const val TONE_LOW = 7
    const val TONE_MID = 8
    const val TONE_HIGH = 9

    const val SLOTS = 10

    val slots: List<FilterSlot> = buildList {
        MANUAL_BANDS_HZ.forEachIndexed { index, hz ->
            val kind = when (index) {
                0 -> FilterKind.LOW_SHELF
                MANUAL_BANDS_HZ.lastIndex -> FilterKind.HIGH_SHELF
                else -> FilterKind.BELL
            }
            add(FilterSlot(kind, hz))
        }
        add(FilterSlot(FilterKind.LOW_SHELF, 250f))
        add(FilterSlot(FilterKind.BELL, 1_000f))
        add(FilterSlot(FilterKind.HIGH_SHELF, 4_000f))
    }

    /** How far a manual slider travels either way. */
    const val MANUAL_RANGE_DB = 12f

    /** How far the tone pad travels on each axis, in whole steps. */
    const val TONE_STEPS = 5

    /** Decibels per step of the pad, so a corner is ±6 dB. */
    const val TONE_DB_PER_STEP = 1.2f

    /** Frequency of the tone pad's tilt pair, for the UI to describe. */
    val TONE_TILT_HZ = floatArrayOf(250f, 4_000f)
}

/** Bounds every PEQ band is clamped to, wherever it came from (UI, file, backup). */
object PeqLimits {
    const val MIN_BANDS = 1
    const val MAX_BANDS = 20
    const val DEFAULT_BANDS = 10
    const val MIN_HZ = 20f
    const val MAX_HZ = 20_000f
    const val MAX_GAIN_DB = 15f
    const val MIN_Q = 0.1f
    const val MAX_Q = 18f
    const val MIN_PREAMP_DB = -24f
    const val MAX_PREAMP_DB = 12f
}

/**
 * One user-facing parametric band. Unlike the fixed [EqLayout] slots, every
 * field here is the listener's (or an imported AutoEQ profile's) to choose.
 * Gain is ignored by LP/HP/notch sections, matching Equalizer APO semantics.
 */
data class PeqBand(
    val enabled: Boolean = true,
    val frequencyHz: Float = 1_000f,
    val gainDb: Float = 0f,
    val q: Float = 1f,
    val type: FilterKind = FilterKind.BELL,
    /**
     * Stable identity for this band across edits, assigned by AppSettings
     * (0 = unassigned, e.g. freshly parsed). The processor uses it to tell
     * "the same band, retuned" (glide) from "a different band now sits in
     * this slot" after a delete/import (dip and swap). Never serialised:
     * identity only matters within one running session.
     */
    val id: Long = 0L,
) {
    fun clamped(): PeqBand = copy(
        frequencyHz = frequencyHz.takeIf { it.isFinite() }?.coerceIn(PeqLimits.MIN_HZ, PeqLimits.MAX_HZ)
            ?: 1_000f,
        gainDb = gainDb.takeIf { it.isFinite() }?.coerceIn(-PeqLimits.MAX_GAIN_DB, PeqLimits.MAX_GAIN_DB)
            ?: 0f,
        q = q.takeIf { it.isFinite() }?.coerceIn(PeqLimits.MIN_Q, PeqLimits.MAX_Q) ?: 1f,
    )
}

/**
 * A named PEQ tuning: its explicit preamp plus its bands.
 *
 * [userPreampDb]/[autoMakeUpEnabled] are the lossless pair UMtify itself
 * saves: when both are present they are applied separately (user preamp in
 * the processor, make-up from the curve) so a round-trip never loses
 * attenuation to the folded [preampDb] clamp. Null means the profile came
 * from an external/legacy source carrying only the explicit [preampDb].
 */
data class PeqProfile(
    val name: String,
    val preampDb: Float = 0f,
    val bands: List<PeqBand> = defaultPeqBands(),
    val userPreampDb: Float? = null,
    val autoMakeUpEnabled: Boolean? = null,
) {
    fun clamped(): PeqProfile = copy(
        name = name.trim().ifBlank { "PEQ" },
        preampDb = preampDb.takeIf { it.isFinite() }
            ?.coerceIn(PeqLimits.MIN_PREAMP_DB, PeqLimits.MAX_PREAMP_DB) ?: 0f,
        bands = bands.take(PeqLimits.MAX_BANDS).map { it.clamped() }
            .ifEmpty { defaultPeqBands() },
        userPreampDb = userPreampDb?.takeIf { it.isFinite() }
            ?.coerceIn(PeqLimits.MIN_PREAMP_DB, PeqLimits.MAX_PREAMP_DB),
        autoMakeUpEnabled = autoMakeUpEnabled,
    )
}

/** The flat 10-band starting point a fresh PEQ tab opens with. */
fun defaultPeqBands(): List<PeqBand> =
    listOf(31f, 62f, 125f, 250f, 500f, 1_000f, 2_000f, 4_000f, 8_000f, 16_000f)
        .map { PeqBand(frequencyHz = it) }

/**
 * A tuning, rendered: what every section is set to right now.
 *
 * The Dynamic/Manual tabs render into the fixed ten [EqLayout] slots; the PEQ
 * tab renders 1–20 free bands. Both arrive here as parallel arrays so the
 * processor runs one cascade either way. [frequenciesHz], [kinds] and
 * [enabled] default to the [EqLayout] identity for the legacy ten-slot curves.
 *
 * Gains and Qs both, because Broad/Focused moves Q while the pad stays put —
 * see [toneCurve].
 */
class EqCurve(
    val gainsDb: FloatArray,
    val qs: FloatArray,
    /**
     * Make-up attenuation, always at or below zero: three quarters of however far the
     * curve's loudest point was pushed up.
     *
     * Three quarters rather than all of it. Taking the whole boost back assumes the
     * music has full-scale content sitting exactly on the boosted frequency,
     * which almost nothing does, and the price of that assumption was every
     * boost reading as "the track got quieter" — a +6 dB bass lift left the
     * bass where it was and turned everything else down 6 dB. The overs the
     * remaining quarter lets through are rare and brief, and [PeakLimiter] takes
     * them instead.
     */
    val preampDb: Float,
    val frequenciesHz: FloatArray = FloatArray(gainsDb.size) { index ->
        EqLayout.slots.getOrElse(index) { FilterSlot(FilterKind.BELL, 1_000f) }.frequencyHz
    },
    val kinds: Array<FilterKind> = Array(gainsDb.size) { index ->
        EqLayout.slots.getOrElse(index) { FilterSlot(FilterKind.BELL, 1_000f) }.kind
    },
    val enabled: BooleanArray = BooleanArray(gainsDb.size) { true },
    /**
     * Per-slot identity (see [PeqBand.id]). Legacy ten-slot curves use
     * negative slot indices, PEQ bands their positive ids, so a mode switch
     * or delete-shift reads as a content swap, not a retune.
     */
    val slotKeys: LongArray = LongArray(gainsDb.size) { index -> -(index + 1).toLong() },
) {
    /** How many sections this curve asks the processor to run. */
    val bandCount: Int get() = gainsDb.size.coerceIn(0, PeqLimits.MAX_BANDS)

    companion object {
        val FLAT = of(FloatArray(EqLayout.SLOTS), FloatArray(EqLayout.SLOTS) { 0.707f })

        /** Builds a legacy ten-slot curve and works out the attenuation it needs. */
        fun of(gainsDb: FloatArray, qs: FloatArray): EqCurve =
            EqCurve(gainsDb, qs, preampFor(gainsDb, qs))

        /** Builds a free-band curve; [autoMakeup] off leaves preamp to the caller. */
        fun ofBands(bands: List<PeqBand>, autoMakeup: Boolean): EqCurve {
            val clamped = bands.take(PeqLimits.MAX_BANDS).map { it.clamped() }
                .ifEmpty { defaultPeqBands() }
            val gains = FloatArray(clamped.size) { clamped[it].gainDb }
            val qs = FloatArray(clamped.size) { clamped[it].q }
            val frequencies = FloatArray(clamped.size) { clamped[it].frequencyHz }
            val kinds = Array(clamped.size) { clamped[it].type }
            val enabled = BooleanArray(clamped.size) { clamped[it].enabled }
            val makeup = if (autoMakeup) {
                preampFor(gains, qs, frequencies, kinds, enabled)
            } else {
                0f
            }
            val keys = LongArray(clamped.size) { index ->
                val id = clamped[index].id
                if (id != 0L) id else -(index + 1).toLong()
            }
            return EqCurve(gains, qs, makeup, frequencies, kinds, enabled, keys)
        }
    }
}

/**
 * The PEQ tab's bands, as a curve. With [autoMakeup] the curve carries the
 * usual three-quarter make-up; without it an explicit (e.g. AutoEQ-supplied)
 * preamp is applied by the caller alone, never double-penalised.
 */
fun peqCurve(bands: List<PeqBand>, autoMakeup: Boolean = true): EqCurve =
    EqCurve.ofBands(bands, autoMakeup)

/** The seven sliders, as a curve. Slots the tone pad owns stay flat. */
fun manualCurve(bandsDb: List<Float>): EqCurve {
    val gains = FloatArray(EqLayout.SLOTS)
    val qs = FloatArray(EqLayout.SLOTS) { 0.707f }
    for (band in 0 until EqLayout.MANUAL_COUNT) {
        gains[EqLayout.MANUAL_FIRST + band] =
            bandsDb.getOrElse(band) { 0f }.coerceIn(-EqLayout.MANUAL_RANGE_DB, EqLayout.MANUAL_RANGE_DB)
        qs[EqLayout.MANUAL_FIRST + band] = EqLayout.MANUAL_Q
    }
    return EqCurve.of(gains, qs)
}

/**
 * The tone pad, as a curve. Slots the manual tab owns stay flat.
 *
 * [x] tilts: left is warm (low shelf up, high shelf down), right is bright, and
 * the two move by the same amount in opposite directions so the middle of the
 * spectrum — where most of a mix lives — keeps its level whichever way the puck
 * goes. [y] is the contour: down scoops the mids into a V, up pushes them
 * forward.
 *
 * [focused] narrows all three. Apple describes the two settings as wider ranges
 * with a richer sound against specific ranges with less distraction, which is a
 * description of bandwidth and nothing else, so that is the only thing it
 * changes.
 */
fun toneCurve(x: Int, y: Int, focused: Boolean): EqCurve {
    val gains = FloatArray(EqLayout.SLOTS)
    val qs = FloatArray(EqLayout.SLOTS) { 0.707f }
    val steps = EqLayout.TONE_STEPS
    val tilt = x.coerceIn(-steps, steps) * EqLayout.TONE_DB_PER_STEP
    val contour = y.coerceIn(-steps, steps) * EqLayout.TONE_DB_PER_STEP

    gains[EqLayout.TONE_LOW] = -tilt
    gains[EqLayout.TONE_HIGH] = tilt
    gains[EqLayout.TONE_MID] = contour

    val shelfQ = if (focused) 0.8f else 0.5f
    val bellQ = if (focused) 1.4f else 0.7f
    qs[EqLayout.TONE_LOW] = shelfQ
    qs[EqLayout.TONE_HIGH] = shelfQ
    qs[EqLayout.TONE_MID] = bellQ
    return EqCurve.of(gains, qs)
}

/**
 * How far down the curve is pulled: [MAKEUP_FRACTION] of its peak boost.
 *
 * Taking the largest single band gain would under-read it: the bands overlap,
 * so two neighbours at +6 dB are worth more than +6 dB between them. This walks
 * the summed response instead — magnitudes multiply through a cascade, so
 * decibels add — and takes its actual peak. Runs on whoever changed the
 * setting, never on the audio thread.
 */
private fun preampFor(gainsDb: FloatArray, qs: FloatArray): Float {
    val frequencies = FloatArray(gainsDb.size) { index ->
        EqLayout.slots.getOrElse(index) { FilterSlot(FilterKind.BELL, 1_000f) }.frequencyHz
    }
    val kinds = Array(gainsDb.size) { index ->
        EqLayout.slots.getOrElse(index) { FilterSlot(FilterKind.BELL, 1_000f) }.kind
    }
    return preampFor(gainsDb, qs, frequencies, kinds, BooleanArray(gainsDb.size) { true })
}

private fun preampFor(
    gainsDb: FloatArray,
    qs: FloatArray,
    frequenciesHz: FloatArray,
    kinds: Array<FilterKind>,
    enabled: BooleanArray,
): Float {
    var peak = 0f
    for (hz in peakSampleFrequencies(gainsDb, qs, frequenciesHz, kinds, enabled)) {
        var sum = 0f
        for (slot in gainsDb.indices) {
            if (!enabled.getOrElse(slot) { true }) continue
            sum += sectionGainDb(
                kinds.getOrElse(slot) { FilterKind.BELL },
                frequenciesHz.getOrElse(slot) { 1_000f },
                gainsDb[slot],
                qs.getOrElse(slot) { 0.707f },
                hz,
            )
        }
        if (sum > peak) peak = sum
    }
    return -peak * MAKEUP_FRACTION
}

/**
 * Frequencies the peak search samples: the coarse log grid plus, around every
 * enabled band, its exact centre and fine log neighbours scaled to its
 * bandwidth. A fixed grid alone steps ~7.5% per point, so a narrow surgical
 * band (+15 dB at Q=18 is ~5% wide) can fall between points and read as
 * ~+6 dB; sampling the centre itself makes the found peak the true one.
 */
private fun peakSampleFrequencies(
    gainsDb: FloatArray,
    qs: FloatArray,
    frequenciesHz: FloatArray,
    kinds: Array<FilterKind>,
    enabled: BooleanArray,
): List<Float> {
    val points = ArrayList<Float>(RESPONSE_POINTS + gainsDb.size * 9)
    for (point in 0 until RESPONSE_POINTS) points += responseFrequency(point)
    for (slot in gainsDb.indices) {
        if (!enabled.getOrElse(slot) { true }) continue
        val kind = kinds.getOrElse(slot) { FilterKind.BELL }
        if (!kind.shapesAtZeroGain && abs(gainsDb[slot]) < 0.01f) continue
        val centre = frequenciesHz.getOrElse(slot) { 1_000f }
            .coerceIn(PeqLimits.MIN_HZ, PeqLimits.MAX_HZ)
        val q = qs.getOrElse(slot) { 0.707f }.coerceIn(PeqLimits.MIN_Q, PeqLimits.MAX_Q)
        // Neighbour offsets as fractions of the band's fractional bandwidth
        // (~1/Q), in log space: exact centre, then ±1/8, ±1/4, ±1/2, ±1
        // bandwidths. Wide bands get coarse neighbours the grid already
        // covers; narrow bands get the dense sampling they need.
        for (fraction in PEAK_NEIGHBOUR_FRACTIONS) {
            val hz = centre * exp(fraction / q)
            points += hz.coerceIn(PeqLimits.MIN_HZ, PeqLimits.MAX_HZ)
        }
    }
    points.sort()
    return points
}

/** Log-spaced across the audible band: 20 Hz to 20 kHz. */
private fun responseFrequency(point: Int): Float {
    val fraction = point.toDouble() / (RESPONSE_POINTS - 1)
    return (20.0 * (1_000.0).pow(fraction)).toFloat()
}

/**
 * One section's contribution at [hz], in decibels.
 *
 * The analog prototypes these are the magnitudes of are exactly what
 * [EqualizerProcessor]'s state-variable mixes realise — the bilinear transform
 * only bends the frequency axis near Nyquist, which is nowhere near where a
 * peak worth attenuating for lands.
 */
internal fun sectionGainDb(slot: FilterSlot, gainDb: Float, q: Float, hz: Float): Float =
    sectionGainDb(slot.kind, slot.frequencyHz, gainDb, q, hz)

internal fun sectionGainDb(
    kind: FilterKind,
    frequencyHz: Float,
    gainDb: Float,
    q: Float,
    hz: Float,
): Float {
    if (!kind.shapesAtZeroGain && abs(gainDb) < 0.01f) return 0f
    if (frequencyHz <= 0f || hz <= 0f) return 0f
    val a = 10.0.pow(gainDb / 40.0)
    val a2 = a * a
    val x = (hz / frequencyHz).toDouble()
    val x2 = x * x
    val safeQ = q.coerceAtLeast(0.05f)
    val qq = (safeQ * safeQ).toDouble()
    val magnitude = when (kind) {
        FilterKind.BELL -> {
            val flat = (1 - x2) * (1 - x2)
            sqrt((flat + x2 * a2 / qq) / (flat + x2 / (a2 * qq)))
        }
        FilterKind.LOW_SHELF -> {
            val common = x2 * a / qq
            a * sqrt(((a - x2) * (a - x2) + common) / ((1 - a * x2) * (1 - a * x2) + common))
        }
        FilterKind.HIGH_SHELF -> {
            val common = x2 * a / qq
            a * sqrt(((1 - a * x2) * (1 - a * x2) + common) / ((a - x2) * (a - x2) + common))
        }
        // Second-order Butterworth-style prototypes the SVF mixes realise:
        // low = v2, high = input - k*v1 - v2, notch = low + high.
        FilterKind.LOW_PASS -> 1.0 / sqrt((1 - x2) * (1 - x2) + x2 / qq)
        FilterKind.HIGH_PASS -> x2 / sqrt((1 - x2) * (1 - x2) + x2 / qq)
        FilterKind.NOTCH -> abs(1 - x2) / sqrt((1 - x2) * (1 - x2) + x2 / qq)
    }
    if (magnitude <= 0.0 || !magnitude.isFinite()) return -120f
    return (20.0 * log10(magnitude)).toFloat().coerceAtLeast(-120f)
}

/** How much of a curve's peak boost [preampFor] takes back; [PeakLimiter] covers the rest. */
private const val MAKEUP_FRACTION = 0.75f

/** Coarse grid under the peak search; band centres/neighbours are added per band. */
private const val RESPONSE_POINTS = 96

/** Log-space neighbour offsets around a band centre, as fractions of 1/Q. */
private val PEAK_NEIGHBOUR_FRACTIONS = floatArrayOf(0f, -0.125f, 0.125f, -0.25f, 0.25f, -0.5f, 0.5f, -1f, 1f)
