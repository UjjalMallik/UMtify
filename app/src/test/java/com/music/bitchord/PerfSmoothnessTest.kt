package com.music.bitchord

import com.music.bitchord.data.model.PLAYER_ART_MAX_DECODE_PX
import com.music.bitchord.data.model.artworkDecodePx
import com.music.bitchord.data.model.cappedArtworkPx
import com.music.bitchord.ui.components.cappedBitmapSize
import com.music.bitchord.ui.components.stableOccurrenceKeys
import com.music.bitchord.ui.performance.BlurTier
import com.music.bitchord.ui.performance.BlurTierPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Surgical smoothness pass guards: the adaptive blur tier gates, the
 * artwork decode bounds, and stable lazy-list key uniqueness.
 */
class PerfSmoothnessTest {

    // ---- Blur tier policy ----

    @Test
    fun `capable device with setting off gets realtime blur`() {
        assertEquals(
            BlurTier.REALTIME_BLUR,
            BlurTierPolicy.tier(
                reduceDynamicBlurSetting = false,
                lowRamDevice = false,
                sdkInt = 34,
                powerSaveMode = false,
            ),
        )
        assertFalse(
            BlurTierPolicy.reduceBlur(
                reduceDynamicBlurSetting = false,
                lowRamDevice = false,
                sdkInt = 31,
                powerSaveMode = false,
            ),
        )
    }

    @Test
    fun `each gate alone forces the translucent fallback`() {
        // The listener's setting.
        assertTrue(BlurTierPolicy.reduceBlur(true, lowRamDevice = false, sdkInt = 34, powerSaveMode = false))
        // Low-RAM hardware, even with the setting turned back off.
        assertTrue(BlurTierPolicy.reduceBlur(false, lowRamDevice = true, sdkInt = 34, powerSaveMode = false))
        // Android < 12 has no RenderEffect blur pipeline.
        assertTrue(BlurTierPolicy.reduceBlur(false, lowRamDevice = false, sdkInt = 30, powerSaveMode = false))
        assertTrue(BlurTierPolicy.reduceBlur(false, lowRamDevice = false, sdkInt = 26, powerSaveMode = false))
        // Power Saver.
        assertTrue(BlurTierPolicy.reduceBlur(false, lowRamDevice = false, sdkInt = 34, powerSaveMode = true))
    }

    @Test
    fun `memory class alone does not drop a capable phone to blur fallback`() {
        // 256 MB heap class is common on capable 6-12 GB Android 12+ phones;
        // only the OEM low-RAM flag constrains blur. Image sizing keeps the
        // stricter classification (bounded decoding preserved).
        assertFalse(isBlurConstrainedDevice(oemLowRam = false, memoryClassMb = 256))
        assertFalse(isBlurConstrainedDevice(oemLowRam = false, memoryClassMb = 128))
        assertTrue(isBlurConstrainedDevice(oemLowRam = true, memoryClassMb = 512))
        assertTrue(isLowRamDevice(oemLowRam = false, memoryClassMb = 256))
        assertFalse(isLowRamDevice(oemLowRam = false, memoryClassMb = 512))
        // Capable non-Power-Saver Android 12+ phone: realtime blur.
        assertEquals(
            BlurTier.REALTIME_BLUR,
            BlurTierPolicy.tier(
                reduceDynamicBlurSetting = false,
                lowRamDevice = isBlurConstrainedDevice(oemLowRam = false, memoryClassMb = 256),
                sdkInt = 31,
                powerSaveMode = false,
            ),
        )
    }

    // ---- Artwork decode bounds ----

    @Test
    fun `row decode follows the dp bound, not the fetch rung`() {
        // 52dp row on a 3x panel: 156px, not 544.
        assertEquals(156, artworkDecodePx(52f, density = 3f))
        // 44dp compact row at 2.625x rounds up.
        assertEquals(116, artworkDecodePx(44f, density = 2.625f))
        // 40dp mini-player at 2x.
        assertEquals(80, artworkDecodePx(40f, density = 2f))
    }

    @Test
    fun `low ram caps effective density at 2x`() {
        assertEquals(104, artworkDecodePx(52f, density = 3f, lowRamDevice = true))
        // Below the cap the bound is unchanged.
        assertEquals(78, artworkDecodePx(52f, density = 1.5f, lowRamDevice = true))
    }

    @Test
    fun `decode bound never exceeds the player cap or drops to zero`() {
        assertEquals(PLAYER_ART_MAX_DECODE_PX, artworkDecodePx(2_000f, density = 4f))
        assertEquals(1, artworkDecodePx(0f, density = 3f))
        assertEquals(1, artworkDecodePx(52f, density = 0f))
        assertEquals(1280, cappedArtworkPx(3_000, PLAYER_ART_MAX_DECODE_PX))
        assertEquals(544, cappedArtworkPx(544, PLAYER_ART_MAX_DECODE_PX))
        assertEquals(1, cappedArtworkPx(0, PLAYER_ART_MAX_DECODE_PX))
    }

    @Test
    fun `local bitmap cap is exact for large requests only`() {
        // Sampled decode of a 3000px sleeve at a 1280 cap lands at 1500;
        // the exact cap brings it to 1280.
        assertEquals(1280 to 1280, cappedBitmapSize(1500, 1500, PLAYER_ART_MAX_DECODE_PX))
        // Aspect is preserved off the long side.
        assertEquals(1280 to 640, cappedBitmapSize(3000, 1500, PLAYER_ART_MAX_DECODE_PX))
        // Already under the cap: untouched.
        assertEquals(1080 to 1080, cappedBitmapSize(1080, 1080, PLAYER_ART_MAX_DECODE_PX))
        // Thumbnail requests keep their sampled size.
        assertEquals(300 to 300, cappedBitmapSize(300, 300, 256))
        assertEquals(0 to 0, cappedBitmapSize(0, 0, PLAYER_ART_MAX_DECODE_PX))
    }

    // ---- Stable keys ----

    @Test
    fun `keys are unique even when every id repeats`() {
        val items = listOf("a", "a", "a", "b", "b", "a")
        val keys = stableOccurrenceKeys(items) { it }
        assertEquals(items.size, keys.toSet().size)
    }

    @Test
    fun `unique ids keep identity across insert and reorder`() {
        val before = stableOccurrenceKeys(listOf("a", "b", "c")) { it }
        val afterInsert = stableOccurrenceKeys(listOf("x", "a", "b", "c")) { it }
        val afterReorder = stableOccurrenceKeys(listOf("c", "a", "b")) { it }
        assertEquals(before, afterInsert.drop(1))
        assertEquals(before.toSet(), afterReorder.toSet())
    }

    @Test
    fun `composite ids separate namespaces`() {
        // Same raw id as a track and as a browse entity must not collide.
        val keys = stableOccurrenceKeys(listOf("track:1", "browse:1", "track:1")) { it }
        assertEquals(3, keys.toSet().size)
        assertEquals("browse:1", keys[1])
    }
}
