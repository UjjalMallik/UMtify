package com.music.bitchord

import com.music.bitchord.ui.player.NowPlayingLayoutTier
import com.music.bitchord.ui.player.calculateNowPlayingLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Width-first square cover with progressively compact controls.
 *
 * Heights are usable dp (window minus status/navigation insets), matching
 * what the screen passes. Defaults are the shipped ones: volume slider on,
 * stats pill on, action row on, font scale 1.
 */
class NowPlayingLayoutTest {

    private fun layout(
        widthDp: Float,
        heightDp: Float,
        volume: Boolean = true,
        fontScale: Float = 1f,
        stats: Boolean = true,
        actionRow: Boolean = true,
    ) = calculateNowPlayingLayout(
        availableWidthDp = widthDp,
        availableHeightDp = heightDp,
        volumeSliderVisible = volume,
        fontScale = fontScale,
        statsVisible = stats,
        actionRowVisible = actionRow,
    )

    @Test
    fun tallPhoneGetsRegularTierAndFullWidthSquareCover() {
        val layout = layout(widthDp = 412f, heightDp = 900f)

        assertEquals(NowPlayingLayoutTier.REGULAR, layout.tier)
        // Full width minus the clean 16dp margin each side, strict square.
        assertEquals(380f, layout.coverSizeDp, 0.01f)
        assertEquals(380f, layout.fullWidthCoverSizeDp, 0.01f)
        assertEquals(16f, layout.coverSideMarginDp, 0.01f)
        assertEquals(16f, layout.horizontalPaddingDp, 0.01f)
        assertFalse(layout.coverShrunk)
        assertEquals(514f, layout.estimatedNonCoverHeightDp, 0.01f)
        assertEquals(894f, layout.estimatedTotalHeightDp, 0.01f)
        assertTrue(layout.estimatedTotalHeightDp <= 900f)
        assertEquals(54f, layout.transportHeightDp, 0.01f)
        assertEquals(24f, layout.waveformHeightDp, 0.01f)
        assertEquals(44f, layout.actionRowHeightDp, 0.01f)
        assertEquals(12f, layout.outputBottomPaddingDp, 0.01f)
        assertEquals(28f, layout.lyricStripHeightDp, 0.01f)
    }

    @Test
    fun shortPhoneWithVolumeSliderCompactsControlsButKeepsFullWidthCover() {
        // 360dp wide at 100% display scaling, short usable height, volume on.
        val layout = layout(widthDp = 360f, heightDp = 760f, volume = true)

        assertEquals(NowPlayingLayoutTier.DENSE, layout.tier)
        assertEquals(328f, layout.coverSizeDp, 0.01f)
        assertEquals(16f, layout.coverSideMarginDp, 0.01f)
        assertFalse(layout.coverShrunk)
        assertEquals(430f, layout.estimatedNonCoverHeightDp, 0.01f)
        assertEquals(758f, layout.estimatedTotalHeightDp, 0.01f)
        assertTrue(layout.estimatedTotalHeightDp <= 760f)
        // The compaction lands on the controls, not the artwork.
        assertEquals(44f, layout.transportHeightDp, 0.01f)
        assertEquals(14f, layout.waveformHeightDp, 0.01f)
        assertEquals(40f, layout.actionRowHeightDp, 0.01f)
        assertEquals(6f, layout.outputBottomPaddingDp, 0.01f)
        assertEquals(24f, layout.lyricStripHeightDp, 0.01f)
        assertEquals(22f, layout.volumeHeightDp, 0.01f)
        assertEquals(4f, layout.seekbarToQualityGapDp, 0.01f)
        assertEquals(6f, layout.qualityToTransportGapDp, 0.01f)
        assertEquals(6f, layout.coverToTitleGapDp, 0.01f)
        assertEquals(26f, layout.statsSlotDp, 0.01f)
    }

    @Test
    fun volumeSliderCompactsTheTierInsteadOfTheCover() {
        val withVolume = layout(widthDp = 360f, heightDp = 745f, volume = true)
        val withoutVolume = layout(widthDp = 360f, heightDp = 745f, volume = false)

        assertEquals(NowPlayingLayoutTier.ULTRA_COMPACT, withVolume.tier)
        assertEquals(NowPlayingLayoutTier.DENSE, withoutVolume.tier)
        // Same full-width square either way; only the rhythm tightens.
        assertEquals(328f, withVolume.coverSizeDp, 0.01f)
        assertEquals(328f, withoutVolume.coverSizeDp, 0.01f)
        assertEquals(728f, withVolume.estimatedTotalHeightDp, 0.01f)
        assertEquals(736f, withoutVolume.estimatedTotalHeightDp, 0.01f)
        assertTrue(withVolume.estimatedTotalHeightDp <= 745f)
        assertTrue(withoutVolume.estimatedTotalHeightDp <= 745f)
    }

    @Test
    fun tierBoundariesAreExactForAShortPhone() {
        // 360dp wide, volume + stats + action row on: each tier's total is
        // non-cover (514/464/430/400) + the 328dp full-width square.
        assertEquals(NowPlayingLayoutTier.REGULAR, layout(360f, 842f).tier)
        assertEquals(NowPlayingLayoutTier.COMPACT, layout(360f, 841f).tier)
        assertEquals(NowPlayingLayoutTier.COMPACT, layout(360f, 792f).tier)
        assertEquals(NowPlayingLayoutTier.DENSE, layout(360f, 791f).tier)
        assertEquals(NowPlayingLayoutTier.DENSE, layout(360f, 758f).tier)
        assertEquals(NowPlayingLayoutTier.ULTRA_COMPACT, layout(360f, 757f).tier)
        assertEquals(NowPlayingLayoutTier.ULTRA_COMPACT, layout(360f, 728f).tier)

        val lastResort = layout(360f, 727f)
        assertEquals(NowPlayingLayoutTier.LAST_RESORT, lastResort.tier)
        assertEquals(327f, lastResort.coverSizeDp, 0.01f)
    }

    @Test
    fun extremeHeightShrinksCoverOnlyByTheShortfall() {
        // Split-screen-like usable height: ultra-compact controls, then the
        // cover gives up exactly what still does not fit.
        val layout = layout(widthDp = 360f, heightDp = 700f)

        assertEquals(NowPlayingLayoutTier.LAST_RESORT, layout.tier)
        assertEquals(328f, layout.fullWidthCoverSizeDp, 0.01f)
        assertEquals(300f, layout.coverSizeDp, 0.01f)
        assertEquals(30f, layout.coverSideMarginDp, 0.01f)
        assertTrue(layout.coverShrunk)
        assertEquals(400f, layout.estimatedNonCoverHeightDp, 0.01f)
        assertEquals(700f, layout.estimatedTotalHeightDp, 0.01f)
        assertEquals(42f, layout.transportHeightDp, 0.01f)
        assertEquals(10f, layout.waveformHeightDp, 0.01f)
        assertEquals(38f, layout.actionRowHeightDp, 0.01f)
        assertEquals(4f, layout.outputBottomPaddingDp, 0.01f)
        assertEquals(20f, layout.volumeHeightDp, 0.01f)

        val sliver = layout(widthDp = 360f, heightDp = 520f)
        assertEquals(NowPlayingLayoutTier.LAST_RESORT, sliver.tier)
        assertEquals(120f, sliver.coverSizeDp, 0.01f)
        assertEquals(520f, sliver.estimatedTotalHeightDp, 0.01f)
    }

    @Test
    fun largerFontScaleCompactsTheTierInsteadOfTheCover() {
        val regular = layout(widthDp = 412f, heightDp = 900f, fontScale = 1f)
        val largeFont = layout(widthDp = 412f, heightDp = 900f, fontScale = 1.3f)

        assertEquals(NowPlayingLayoutTier.REGULAR, regular.tier)
        assertEquals(NowPlayingLayoutTier.COMPACT, largeFont.tier)
        assertEquals(380f, largeFont.coverSizeDp, 0.01f)
        assertFalse(largeFont.coverShrunk)
        assertEquals(489.4f, largeFont.estimatedNonCoverHeightDp, 0.01f)
        assertEquals(869.4f, largeFont.estimatedTotalHeightDp, 0.01f)
        assertTrue(largeFont.estimatedTotalHeightDp <= 900f)
        // Text bands reserve their font-scaled height.
        assertEquals(28.6f, largeFont.lyricStripHeightDp, 0.01f)
        assertEquals(64.8f, largeFont.seekbarReserveHeightDp, 0.01f)
        assertEquals(26f, largeFont.qualityReserveHeightDp, 0.01f)
        assertEquals(32.8f, largeFont.statsSlotDp, 0.01f)

        // Same phone, tighter height: font scale alone moves Dense -> Ultra.
        assertEquals(
            NowPlayingLayoutTier.DENSE,
            layout(widthDp = 393f, heightDp = 792f, fontScale = 1f).tier,
        )
        val tightLargeFont = layout(widthDp = 393f, heightDp = 792f, fontScale = 1.3f)
        assertEquals(NowPlayingLayoutTier.ULTRA_COMPACT, tightLargeFont.tier)
        assertEquals(361f, tightLargeFont.coverSizeDp, 0.01f)
        assertEquals(790.4f, tightLargeFont.estimatedTotalHeightDp, 0.01f)
    }

    @Test
    fun optionalRowsAndTabletCapKeepTheCoverFullWidth() {
        // Action row off frees a whole tier at the same height.
        assertEquals(
            NowPlayingLayoutTier.ULTRA_COMPACT,
            layout(widthDp = 360f, heightDp = 730f, actionRow = true).tier,
        )
        val noActionRow = layout(widthDp = 360f, heightDp = 730f, actionRow = false)
        assertEquals(NowPlayingLayoutTier.DENSE, noActionRow.tier)
        assertEquals(328f, noActionRow.coverSizeDp, 0.01f)
        assertEquals(714f, noActionRow.estimatedTotalHeightDp, 0.01f)

        // Tablet portrait: the square caps at 560dp and centres.
        val tablet = layout(widthDp = 800f, heightDp = 1200f)
        assertEquals(NowPlayingLayoutTier.REGULAR, tablet.tier)
        assertEquals(560f, tablet.coverSizeDp, 0.01f)
        assertEquals(120f, tablet.coverSideMarginDp, 0.01f)
        assertEquals(1074f, tablet.estimatedTotalHeightDp, 0.01f)
    }
}
