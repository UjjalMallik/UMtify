package com.music.bitchord.ui.player

import kotlin.math.max
import kotlin.math.min

/**
 * Pure portrait-player layout tiers: width-first square cover, controls compact
 * first, cover shrinks only as a last resort.
 *
 * The portrait player used to size the sleeve from whatever height the lower
 * deck happened to leave in its weighted box
 * (`min(maxWidth, maxHeight - gap - header - stats)`), while the deck itself
 * was measured at a near-fixed natural height (a `uiScale` floored at 0.74,
 * blind to the volume row and the font scale). On a shorter phone, at 100%
 * display scaling, or with the volume slider on, every extra dp below the
 * artwork therefore came straight off the cover's side, leaving a small
 * square floating between wide margins.
 *
 * This calculator inverts that: the cover is the full content width
 * (window width minus [HORIZONTAL_PADDING_DP] each side, capped at
 * [MAX_COVER_DP] for tablets), and the vertical rhythm below it is chosen
 * from progressively compact tiers until the estimated total height fits the
 * usable window height. Only when even the most compact tier cannot fit a
 * full-width square (split-screen, a very short window) does the cover give
 * up size, and then only by the exact shortfall.
 *
 * All values are plain dp floats so the tiers are unit-testable without
 * Compose. [calculateNowPlayingLayout] is the only entry point; the screen
 * maps the returned fields onto its spacers and control heights verbatim.
 */
enum class NowPlayingLayoutTier {
    /** Roomy rhythm: the design baseline. */
    REGULAR,

    /** First tightening: smaller gaps, 48dp transport, shorter waveform. */
    COMPACT,

    /** Short phone / volume slider on: 44dp transport, tight gaps. */
    DENSE,

    /** Very tight: every gap and control at its floor, cover still full width. */
    ULTRA_COMPACT,

    /** Ultra-compact controls and a cover shrunk by the exact shortfall. */
    LAST_RESORT,
}

/** Side margin the cover (and the whole content column) keeps. */
internal const val NOW_PLAYING_HORIZONTAL_PADDING_DP = 16f

/** Widest the square cover ever gets; past this the column centres (tablet). */
internal const val NOW_PLAYING_MAX_COVER_DP = 560f

/** Smallest cover the last-resort tier will ask for. */
internal const val NOW_PLAYING_MIN_COVER_DP = 72f

// Fixed bands the tiers cannot compact: the dismiss strip above the artwork,
// the title/artist header under it, and the output chip's 48dp touch target.
private const val TOP_STRIP_DP = 32f
private const val HEADER_DP = 60f
private const val OUTPUT_TOUCH_DP = 48f

// Headroom so rounding, a taller-than-modelled label, or a 1dp inset
// disagreement compacts a tier instead of shaving the cover.
private const val SAFETY_RESERVE_DP = 4f

// The seekbar's own touch height (44dp wavy bar) cannot be compacted from
// the player screen; only the gaps and waveform around it shrink. Its
// timestamp row and the quality label under it are text, so they reserve
// font-scaled height.
private const val SEEK_BAR_TOUCH_DP = 44f
private const val SEEK_TIMESTAMP_DP = 16f
private const val QUALITY_LABEL_DP = 20f

// Stats-for-nerds pill: a 16sp line in 8dp of vertical padding, floored at
// the 24dp the badge reserves for itself.
private const val STATS_BADGE_DP = 24f
private const val STATS_LINE_DP = 16f
private const val STATS_BADGE_PADDING_DP = 8f

/**
 * One tier's vertical rhythm. Every field is applied by the screen as-is;
 * [estimatedNonCoverHeightDp] is the budget those fields (plus the fixed
 * bands) add up to for the inputs the layout was calculated with.
 */
data class NowPlayingLayout(
    val tier: NowPlayingLayoutTier,
    /** The square cover's side. Full width unless [tier] is LAST_RESORT. */
    val coverSizeDp: Float,
    /** What a full-width square would be for this window width. */
    val fullWidthCoverSizeDp: Float,
    /** Visual margin each side of the cover: 16dp unless shrunk/centred. */
    val coverSideMarginDp: Float,
    val horizontalPaddingDp: Float,
    /** Estimated height of everything except the cover, safety included. */
    val estimatedNonCoverHeightDp: Float,
    /** [estimatedNonCoverHeightDp] + [coverSizeDp]. */
    val estimatedTotalHeightDp: Float,
    val artBoxTopPaddingDp: Float,
    val artBoxBottomPaddingDp: Float,
    /** Clear air between the cover's bottom edge and the stats/title block. */
    val coverToTitleGapDp: Float,
    /** Reserved stats-pill slot (badge + gap), 0 when stats are off. */
    val statsSlotDp: Float,
    val statsTitleGapDp: Float,
    val lyricStripHeightDp: Float,
    /** Reserved seekbar + timestamps height (not directly applied). */
    val seekbarReserveHeightDp: Float,
    val seekbarToQualityGapDp: Float,
    /** Reserved quality-label height (not directly applied). */
    val qualityReserveHeightDp: Float,
    val qualityToTransportGapDp: Float,
    /** Play/pause pill (and skip discs) height. */
    val transportHeightDp: Float,
    val transportToWaveformGapDp: Float,
    val waveformHeightDp: Float,
    val volumeTopGapDp: Float,
    val volumeHeightDp: Float,
    val volumeBottomGapDp: Float,
    /** Spacer used instead of the volume section when the slider is off. */
    val noVolumeGapDp: Float,
    val actionRowHeightDp: Float,
    val actionToOutputGapDp: Float,
    val outputBottomPaddingDp: Float,
    val deckBottomSpacerDp: Float,
) {
    /** True when the cover had to give up full width (last resort only). */
    val coverShrunk: Boolean get() = coverSizeDp < fullWidthCoverSizeDp
}

/** The compactable rhythm of one tier, before font/visibility adjustments. */
private data class TierMetrics(
    val tier: NowPlayingLayoutTier,
    val artBoxTopPaddingDp: Float,
    val artBoxBottomPaddingDp: Float,
    val coverToTitleGapDp: Float,
    val statsTitleGapDp: Float,
    val lyricStripHeightDp: Float,
    val seekbarToQualityGapDp: Float,
    val qualityToTransportGapDp: Float,
    val transportHeightDp: Float,
    val transportToWaveformGapDp: Float,
    val waveformHeightDp: Float,
    val volumeTopGapDp: Float,
    val volumeHeightDp: Float,
    val volumeBottomGapDp: Float,
    val noVolumeGapDp: Float,
    val actionRowHeightDp: Float,
    val actionToOutputGapDp: Float,
    val outputBottomPaddingDp: Float,
    val deckBottomSpacerDp: Float,
)

private val TIER_METRICS = listOf(
    TierMetrics(
        tier = NowPlayingLayoutTier.REGULAR,
        artBoxTopPaddingDp = 6f,
        artBoxBottomPaddingDp = 4f,
        coverToTitleGapDp = 10f,
        statsTitleGapDp = 6f,
        lyricStripHeightDp = 28f,
        seekbarToQualityGapDp = 10f,
        qualityToTransportGapDp = 14f,
        transportHeightDp = 54f,
        transportToWaveformGapDp = 4f,
        waveformHeightDp = 24f,
        volumeTopGapDp = 4f,
        volumeHeightDp = 26f,
        volumeBottomGapDp = 4f,
        noVolumeGapDp = 6f,
        actionRowHeightDp = 44f,
        actionToOutputGapDp = 8f,
        outputBottomPaddingDp = 12f,
        deckBottomSpacerDp = 8f,
    ),
    TierMetrics(
        tier = NowPlayingLayoutTier.COMPACT,
        artBoxTopPaddingDp = 4f,
        artBoxBottomPaddingDp = 2f,
        coverToTitleGapDp = 8f,
        statsTitleGapDp = 4f,
        lyricStripHeightDp = 26f,
        seekbarToQualityGapDp = 6f,
        qualityToTransportGapDp = 8f,
        transportHeightDp = 48f,
        transportToWaveformGapDp = 2f,
        waveformHeightDp = 18f,
        volumeTopGapDp = 2f,
        volumeHeightDp = 24f,
        volumeBottomGapDp = 2f,
        noVolumeGapDp = 4f,
        actionRowHeightDp = 42f,
        actionToOutputGapDp = 6f,
        outputBottomPaddingDp = 8f,
        deckBottomSpacerDp = 6f,
    ),
    TierMetrics(
        tier = NowPlayingLayoutTier.DENSE,
        artBoxTopPaddingDp = 2f,
        artBoxBottomPaddingDp = 0f,
        coverToTitleGapDp = 6f,
        statsTitleGapDp = 2f,
        lyricStripHeightDp = 24f,
        seekbarToQualityGapDp = 4f,
        qualityToTransportGapDp = 6f,
        transportHeightDp = 44f,
        transportToWaveformGapDp = 2f,
        waveformHeightDp = 14f,
        volumeTopGapDp = 2f,
        volumeHeightDp = 22f,
        volumeBottomGapDp = 0f,
        noVolumeGapDp = 2f,
        actionRowHeightDp = 40f,
        actionToOutputGapDp = 4f,
        outputBottomPaddingDp = 6f,
        deckBottomSpacerDp = 4f,
    ),
    TierMetrics(
        tier = NowPlayingLayoutTier.ULTRA_COMPACT,
        artBoxTopPaddingDp = 0f,
        artBoxBottomPaddingDp = 0f,
        coverToTitleGapDp = 4f,
        statsTitleGapDp = 2f,
        lyricStripHeightDp = 22f,
        seekbarToQualityGapDp = 2f,
        qualityToTransportGapDp = 4f,
        transportHeightDp = 42f,
        transportToWaveformGapDp = 0f,
        waveformHeightDp = 10f,
        volumeTopGapDp = 0f,
        volumeHeightDp = 20f,
        volumeBottomGapDp = 0f,
        noVolumeGapDp = 0f,
        actionRowHeightDp = 38f,
        actionToOutputGapDp = 2f,
        outputBottomPaddingDp = 4f,
        deckBottomSpacerDp = 2f,
    ),
)

/**
 * Picks the roomiest tier whose full-width square cover plus compacted
 * controls fit [availableHeightDp].
 *
 * @param availableWidthDp window width in dp (display scaling already
 *   reflected, as the measured constraints report it).
 * @param availableHeightDp usable window height in dp: window height minus
 *   the status- and navigation-bar insets the player column pads for, so the
 *   estimate is everything that must fit above the gesture bar.
 * @param volumeSliderVisible whether the inline volume row is shown; it
 *   costs its height plus gaps, and compacts the tier instead of the cover.
 * @param fontScale effective font scale; larger text reserves taller
 *   lyric/timestamp/quality/header bands and so compacts earlier.
 * @param statsVisible whether the stats-for-nerds pill slot is reserved.
 * @param actionRowVisible whether the bottom action row is shown.
 */
fun calculateNowPlayingLayout(
    availableWidthDp: Float,
    availableHeightDp: Float,
    volumeSliderVisible: Boolean,
    fontScale: Float,
    statsVisible: Boolean = true,
    actionRowVisible: Boolean = true,
): NowPlayingLayout {
    val width = max(availableWidthDp, 0f)
    val height = max(availableHeightDp, 0f)
    val fs = fontScale.coerceIn(0.85f, 2f)

    val fullWidthCover = min(
        max(width - NOW_PLAYING_HORIZONTAL_PADDING_DP * 2f, 0f),
        NOW_PLAYING_MAX_COVER_DP,
    )

    // Text-bearing bands grow with the font scale. The header itself is a
    // fixed 60dp box, so its extra is reserve only: it pushes the tier
    // compact sooner rather than letting large text squeeze the cover.
    val lyricFloor = 22f * fs
    val seekbarReserve = SEEK_BAR_TOUCH_DP + SEEK_TIMESTAMP_DP * fs
    val qualityReserve = QUALITY_LABEL_DP * fs
    val headerReserve = HEADER_DP + 24f * max(fs - 1f, 0f)
    val statsBadge = max(STATS_BADGE_DP, STATS_LINE_DP * fs + STATS_BADGE_PADDING_DP)

    fun layoutFor(metrics: TierMetrics, tier: NowPlayingLayoutTier, cover: Float): NowPlayingLayout {
        val lyricStrip = max(metrics.lyricStripHeightDp, lyricFloor)
        val statsSlot = if (statsVisible) statsBadge + metrics.statsTitleGapDp else 0f
        val volumeSection = if (volumeSliderVisible) {
            metrics.volumeTopGapDp + metrics.volumeHeightDp + metrics.volumeBottomGapDp
        } else {
            metrics.noVolumeGapDp
        }
        val actionSection = if (actionRowVisible) {
            metrics.actionRowHeightDp + metrics.actionToOutputGapDp
        } else {
            0f
        }
        val nonCover = TOP_STRIP_DP +
            metrics.artBoxTopPaddingDp + metrics.artBoxBottomPaddingDp +
            metrics.coverToTitleGapDp + statsSlot + headerReserve +
            lyricStrip + seekbarReserve + metrics.seekbarToQualityGapDp +
            qualityReserve + metrics.qualityToTransportGapDp +
            metrics.transportHeightDp + metrics.transportToWaveformGapDp +
            metrics.waveformHeightDp +
            volumeSection + actionSection +
            OUTPUT_TOUCH_DP + metrics.outputBottomPaddingDp +
            metrics.deckBottomSpacerDp + SAFETY_RESERVE_DP
        return NowPlayingLayout(
            tier = tier,
            coverSizeDp = cover,
            fullWidthCoverSizeDp = fullWidthCover,
            coverSideMarginDp = max((width - cover) / 2f, 0f),
            horizontalPaddingDp = NOW_PLAYING_HORIZONTAL_PADDING_DP,
            estimatedNonCoverHeightDp = nonCover,
            estimatedTotalHeightDp = nonCover + cover,
            artBoxTopPaddingDp = metrics.artBoxTopPaddingDp,
            artBoxBottomPaddingDp = metrics.artBoxBottomPaddingDp,
            coverToTitleGapDp = metrics.coverToTitleGapDp,
            statsSlotDp = statsSlot,
            statsTitleGapDp = metrics.statsTitleGapDp,
            lyricStripHeightDp = lyricStrip,
            seekbarReserveHeightDp = seekbarReserve,
            seekbarToQualityGapDp = metrics.seekbarToQualityGapDp,
            qualityReserveHeightDp = qualityReserve,
            qualityToTransportGapDp = metrics.qualityToTransportGapDp,
            transportHeightDp = metrics.transportHeightDp,
            transportToWaveformGapDp = metrics.transportToWaveformGapDp,
            waveformHeightDp = metrics.waveformHeightDp,
            volumeTopGapDp = metrics.volumeTopGapDp,
            volumeHeightDp = metrics.volumeHeightDp,
            volumeBottomGapDp = metrics.volumeBottomGapDp,
            noVolumeGapDp = metrics.noVolumeGapDp,
            actionRowHeightDp = metrics.actionRowHeightDp,
            actionToOutputGapDp = metrics.actionToOutputGapDp,
            outputBottomPaddingDp = metrics.outputBottomPaddingDp,
            deckBottomSpacerDp = metrics.deckBottomSpacerDp,
        )
    }

    for (metrics in TIER_METRICS) {
        val layout = layoutFor(metrics, metrics.tier, fullWidthCover)
        if (layout.estimatedTotalHeightDp <= height) return layout
    }

    // Last resort: ultra-compact controls, cover shrunk by the exact
    // shortfall (floored, so a split-screen sliver still shows artwork; the
    // screen's own box cap remains the final guard against overlap).
    val ultra = TIER_METRICS.last()
    val ultraLayout = layoutFor(ultra, NowPlayingLayoutTier.LAST_RESORT, fullWidthCover)
    val shrunkCover = (height - ultraLayout.estimatedNonCoverHeightDp)
        .coerceIn(min(NOW_PLAYING_MIN_COVER_DP, fullWidthCover), fullWidthCover)
    return layoutFor(ultra, NowPlayingLayoutTier.LAST_RESORT, shrunkCover)
}
