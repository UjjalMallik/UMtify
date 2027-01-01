package com.music.bitchord

import com.music.bitchord.extensions.CuratedCatalog
import com.music.bitchord.extensions.ExtensionPackage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * Every zip shipped in `assets/extensions/` must pass the
 * exact gate install/update/seeding run on device
 * ([ExtensionPackage.read], which enforces
 * `Manifest.problems()`), and the curated catalog must
 * describe the zip it ships — same id, version,
 * versionCode and declared actions.
 *
 * Regression guard for 2027-01-01: Qobuz 1.2.0 and
 * Lossless FLAC 1.1.4 shipped with manifest text over
 * the validation limits (an 81/83-character action
 * "why", a 174-character welcome step), so their
 * updates were refused on device and fresh installs
 * never seeded them, while CI stayed green because no
 * test read the real bundled zips.
 */
class BundledExtensionsTest {

    private val extensionsDir: File by lazy {
        val projectRoot = File(".").canonicalFile
        val fromRoot = File(projectRoot, "app/src/main/assets/extensions")
        if (fromRoot.isDirectory) {
            fromRoot
        } else {
            File(projectRoot, "src/main/assets/extensions")
        }
    }

    @Test
    fun `every bundled extension zip passes the install gate`() {
        val zips = extensionsDir.listFiles { f -> f.extension == "zip" }
            ?.sortedBy { it.name }
            .orEmpty()
        assertTrue(
            "no bundled extension zips found in $extensionsDir",
            zips.isNotEmpty(),
        )
        for (zip in zips) {
            val pkg = try {
                ExtensionPackage.read(zip.readBytes())
            } catch (e: Exception) {
                fail("${zip.name} refused by the install gate: ${e.message}")
                throw e
            }
            assertEquals(
                "${zip.name}: manifest problems must be empty",
                emptyList<String>(),
                pkg.manifest.problems(),
            )
            assertTrue(
                "${zip.name}: bundled extension must stream or download audio",
                pkg.manifest.isInstallableAudioExtension(),
            )
        }
    }

    @Test
    fun `curated catalog describes the bundled zips exactly`() {
        val catalog = CuratedCatalog.parse(
            File(extensionsDir, CuratedCatalog.ASSET_NAME).readText(),
        )
        val bundled = catalog.entries.filter { it.bundledAsset != null }
        assertTrue("curated catalog has no bundled entries", bundled.isNotEmpty())

        // Every shipped zip is catalogued, and every
        // catalogued zip ships: neither side drifts.
        val zipNames = extensionsDir.listFiles { f -> f.extension == "zip" }
            ?.map { it.name }
            ?.toSet()
            .orEmpty()
        assertEquals(
            "bundled zips and catalog bundledAsset entries must match",
            zipNames,
            bundled.map { it.bundledAsset }.toSet(),
        )

        for (entry in bundled) {
            val pkg = ExtensionPackage.read(
                File(extensionsDir, entry.bundledAsset!!).readBytes(),
            )
            val manifest = pkg.manifest
            assertEquals("${entry.key}: id", manifest.id, entry.id)
            assertEquals("${entry.key}: name", manifest.name, entry.name)
            assertEquals("${entry.key}: version", manifest.version, entry.version)
            assertEquals(
                "${entry.key}: versionCode",
                manifest.versionCode,
                entry.versionCode,
            )
            assertEquals("${entry.key}: author", manifest.author, entry.author)
            assertEquals(
                "${entry.key}: category",
                manifest.category,
                entry.category,
            )
            assertEquals(
                "${entry.key}: minAppVersion",
                manifest.minAppVersion,
                entry.minAppVersion,
            )
            assertEquals(
                "${entry.key}: declared actions",
                manifest.declared().map { it.name },
                entry.actions,
            )
        }
    }
}
