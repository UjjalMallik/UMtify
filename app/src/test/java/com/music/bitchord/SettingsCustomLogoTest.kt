package com.music.bitchord

import com.music.bitchord.data.settings.AudioQuality
import com.music.bitchord.data.sources.LosslessPolicy
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Settings account card, lossless-control visibility and the single custom
 * logo slot: the pure rules directly, the Compose wiring by source text
 * (the pattern LosslessStreamingUpgradeTest uses for screen rows).
 */
class SettingsCustomLogoTest {

    private fun source(relative: String): String {
        val root = File(".").canonicalFile
        return listOf(
            File(root, "app/src/main/java/$relative"),
            File(root, "src/main/java/$relative"),
        ).first { it.exists() }.readText()
    }

    // ---- 1. No duplicate Sign out on the Settings account card -----------

    @Test
    fun `settings account card has no sign out, account detail keeps it`() {
        val settings = source("com/music/bitchord/ui/screens/SettingsSheet.kt")
        assertFalse(settings.contains("R.string.sign_out"))
        assertFalse(settings.contains("onSignOut"))
        // The profile card still opens the account detail screen, and that
        // screen still owns the one Sign out row.
        assertTrue(settings.contains("onClick = onAccountScrobbling"))
        val account = source("com/music/bitchord/ui/screens/AccountAndScrobblingScreen.kt")
        assertTrue(account.contains("DestructiveRow(label = stringResource(R.string.sign_out)"))
    }

    // ---- 3. Lossless controls hidden unless a network is Lossless --------

    @Test
    fun `lossless controls visible only when a network ceiling is lossless`() {
        assertFalse(
            LosslessPolicy.losslessControlsVisible(AudioQuality.HIGH, AudioQuality.HIGH),
        )
        assertFalse(
            LosslessPolicy.losslessControlsVisible(AudioQuality.MEDIUM, AudioQuality.LOW),
        )
        assertFalse(
            LosslessPolicy.losslessControlsVisible(AudioQuality.HIGH, AudioQuality.MEDIUM),
        )
        assertTrue(
            LosslessPolicy.losslessControlsVisible(AudioQuality.LOSSLESS, AudioQuality.HIGH),
        )
        assertTrue(
            LosslessPolicy.losslessControlsVisible(AudioQuality.HIGH, AudioQuality.LOSSLESS),
        )
        assertTrue(
            LosslessPolicy.losslessControlsVisible(
                AudioQuality.LOSSLESS, AudioQuality.LOSSLESS,
            ),
        )
        // Visibility is not permission: on the active High connection the
        // runtime gate still refuses lossless however the other network is set.
        assertFalse(LosslessPolicy.losslessAllowed(AudioQuality.HIGH, true))
    }

    @Test
    fun `settings gates both lossless rows on visibility helper`() {
        val settings = source("com/music/bitchord/ui/screens/SettingsSheet.kt")
        assertTrue(
            settings.contains(
                "LosslessPolicy.losslessControlsVisible(wifiQuality, cellularQuality)",
            ),
        )
        // Hiding must not reset the stored switch/tier.
        assertFalse(settings.contains("setEnableLosslessStreaming(false)"))
    }

    // ---- 5. Single custom logo slot ---------------------------------------

    @Test
    fun `custom logo add replace remove and built-in transitions`() {
        val empty = CustomAppLogo.State()
        val added = CustomAppLogo.afterSave(empty)
        assertTrue(added.exists)
        assertTrue(added.selected)

        // Replace: still one slot, still selected, revision moves so caches
        // and Recents repaint instead of serving the old bitmap.
        val replaced = CustomAppLogo.afterSave(added)
        assertTrue(replaced.exists)
        assertTrue(replaced.selected)
        assertTrue(replaced.revision > added.revision)

        // Picking a built-in deselects but keeps the file for re-selection.
        val deselected = CustomAppLogo.afterSelectBuiltIn(replaced)
        assertTrue(deselected.exists)
        assertFalse(deselected.selected)
        assertTrue(CustomAppLogo.afterSelectCustom(deselected).selected)

        // Remove: back to no custom logo (the UI re-applies Default).
        val removed = CustomAppLogo.afterRemove(replaced)
        assertFalse(removed.exists)
        assertFalse(removed.selected)
        assertTrue(removed.revision > replaced.revision)
        // Nothing to select once removed.
        assertFalse(CustomAppLogo.afterSelectCustom(removed).selected)

        // Cold start: a persisted selection counts only if the file survived.
        assertTrue(CustomAppLogo.restored(true, true, 7L).selected)
        assertFalse(CustomAppLogo.restored(false, true, 7L).selected)
        assertFalse(CustomAppLogo.restored(true, false, 7L).selected)
    }

    @Test
    fun `custom logo file core replaces in place and deletes cleanly`() {
        val dir = Files.createTempDirectory("custom-logo").toFile()
        try {
            assertTrue(CustomAppLogo.writeStaged(dir, byteArrayOf(1, 2, 3)))
            val file = CustomAppLogo.logoFileIn(dir)
            assertEquals("custom_logo.png", file.name)
            assertEquals("branding", file.parentFile?.name)
            assertTrue(file.readBytes().contentEquals(byteArrayOf(1, 2, 3)))

            // Replace overwrites the one slot; no staged file is left behind.
            assertTrue(CustomAppLogo.writeStaged(dir, byteArrayOf(9, 8)))
            assertTrue(file.readBytes().contentEquals(byteArrayOf(9, 8)))
            assertEquals(
                listOf("custom_logo.png"),
                file.parentFile?.list()?.sorted(),
            )

            // An empty write is refused and the working logo survives.
            assertFalse(CustomAppLogo.writeStaged(dir, ByteArray(0)))
            assertTrue(file.readBytes().contentEquals(byteArrayOf(9, 8)))

            CustomAppLogo.deleteFrom(dir)
            assertFalse(file.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `crop math keeps the square covered and in bounds`() {
        // Wide source: cover scale is set by the short edge, centred.
        val wide = CustomLogoCropMath.initial(2000, 1000, 500f)
        assertEquals(0.5f, wide.scale, 0.001f)
        assertEquals(-250f, wide.offsetX, 0.001f)
        assertEquals(0f, wide.offsetY, 0.001f)
        val wideRect = CustomLogoCropMath.sourceRect(2000, 1000, 500f, wide)
        assertEquals(1000, wideRect.size)
        assertEquals(500, wideRect.left)
        assertEquals(0, wideRect.top)

        // Zooming out past cover and panning past the edges both clamp.
        val clamped = CustomLogoCropMath.clamp(2000, 1000, 500f, 0.1f, 300f, -900f)
        assertEquals(0.5f, clamped.scale, 0.001f)
        assertEquals(0f, clamped.offsetX, 0.001f)
        assertEquals(0f, clamped.offsetY, 0.001f)

        // Pinch in about the centre, then the framed square stays inside.
        val zoomed = CustomLogoCropMath.applyGesture(
            previous = wide,
            imageWidth = 2000, imageHeight = 1000, viewportPx = 500f,
            panX = 0f, panY = 0f, zoom = 2f,
            centroidX = 250f, centroidY = 250f,
        )
        assertEquals(1f, zoomed.scale, 0.001f)
        val zoomedRect = CustomLogoCropMath.sourceRect(2000, 1000, 500f, zoomed)
        assertEquals(500, zoomedRect.size)
        assertTrue(zoomedRect.left in 0..1500)
        assertTrue(zoomedRect.top in 0..500)

        // Tall source, hard pan: rect is square and within the bitmap.
        val tall = CustomLogoCropMath.applyGesture(
            previous = CustomLogoCropMath.initial(800, 2400, 400f),
            imageWidth = 800, imageHeight = 2400, viewportPx = 400f,
            panX = -10_000f, panY = -10_000f, zoom = 1f,
            centroidX = 200f, centroidY = 200f,
        )
        val tallRect = CustomLogoCropMath.sourceRect(800, 2400, 400f, tall)
        assertEquals(800, tallRect.size)
        assertEquals(0, tallRect.left)
        assertEquals(1600, tallRect.top)

        // Zoom slider helper zooms around the centre and clamps to MAX_ZOOM.
        val tallInitial = CustomLogoCropMath.initial(800, 2400, 400f)
        val tallZoomed = CustomLogoCropMath.zoomTo(tallInitial, 800, 2400, 400f, 2f)
        assertEquals(1f, tallZoomed.scale, 0.001f)
        val overZoomed = CustomLogoCropMath.zoomTo(tallInitial, 800, 2400, 400f, 99f)
        assertEquals(
            CustomLogoCropMath.coverScale(800, 2400, 400f) * CustomLogoCropMath.MAX_ZOOM,
            overZoomed.scale,
            0.001f,
        )
    }

    @Test
    fun `custom logo wiring uses in-app branding, safe IO decode, and unbounded cropper`() {
        val settings = source("com/music/bitchord/ui/screens/SettingsSheet.kt")
        assertTrue(settings.contains("ActivityResultContracts.PickVisualMedia()"))
        assertTrue(settings.contains("PickVisualMedia.ImageOnly"))
        assertTrue(settings.contains("R.string.app_icon_custom_replace"))
        assertTrue(settings.contains("R.string.app_icon_custom_remove"))
        assertFalse(settings.contains("R.string.app_icon_custom_pin"))
        // Delete reverts to Default; a built-in pick deselects the custom logo.
        assertTrue(settings.contains("AppIcon.apply(context, AppIcon.Default)"))
        assertTrue(settings.contains("CustomAppLogo.deselectForBuiltIn(context)"))

        val store = source("com/music/bitchord/CustomAppLogo.kt")
        assertTrue(store.contains("const val STORED_PX = 512"))
        assertTrue(store.contains("Dispatchers.IO"))
        assertTrue(store.contains("suspend fun verifyOrFallback"))
        assertTrue(store.contains("ExifInterface"))
        assertFalse(store.contains("ShortcutManagerCompat.requestPinShortcut"))

        val dialog = source("com/music/bitchord/ui/components/CustomLogoCropDialog.kt")
        assertTrue(dialog.contains("wrapContentSize(align = Alignment.TopStart, unbounded = true)"))
        assertTrue(dialog.contains("graphicsLayer"))
        assertTrue(dialog.contains("Slider("))
        assertTrue(dialog.contains("R.string.app_icon_custom_crop_reset"))

        val mainActivity = source("com/music/bitchord/MainActivity.kt")
        assertTrue(mainActivity.contains("CustomAppLogo.verifyOrFallback"))
    }
}
