/*
 * Ported from Orpheon (https://github.com/kota-zo/Orpheon),
 * base/extensions/src/main/kotlin/app/myspoti/extensions/Package.kt, GPL-3.0.
 */
package com.music.bitchord.extensions

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class ExtensionPackage(val manifest: Manifest, val script: String, val icon: ByteArray?, val sha256: String) {
    fun localized(tag: String): ExtensionPackage =
        manifest.localized(tag).let { if (it === manifest) this else ExtensionPackage(it, script, icon, sha256) }

    companion object {
        const val MAX_ZIP = 2 * 1024 * 1024
        const val MAX_SCRIPT = 1024 * 1024
        const val MAX_ICON = 256 * 1024
        private val KEPT = setOf("manifest.json", "icon.png", "LICENSE", "LICENSE.txt", "README.md")

        fun read(zip: ByteArray): ExtensionPackage {
            if (zip.size > MAX_ZIP) throw ExtensionException("package larger than ${MAX_ZIP / 1024 / 1024} MB")
            val files = HashMap<String, ByteArray>()
            // Total decompressed budget, not just per-file: 30 entries at
            // the 1 MB per-file cap was a 30 MB heap spike from a 2 MB
            // zip. A real package is a <=1 MB script, a <=256 KB icon and
            // small text files, so MAX_ZIP total is generous.
            var totalBytes = 0L
            ZipInputStream(ByteArrayInputStream(zip)).use { z ->
                var count = 0
                while (true) {
                    val e = z.nextEntry ?: break
                    if (++count > 30) throw ExtensionException("package has more than 30 files")
                    if (e.isDirectory) continue
                    val name = e.name
                    if (name.contains("..") || name.startsWith("/") || name.contains('\\')) {
                        throw ExtensionException("package path not allowed: $name")
                    }
                    val bytes = z.readLimited(MAX_SCRIPT + 1)
                    totalBytes += bytes.size
                    if (totalBytes > MAX_ZIP) {
                        throw ExtensionException("package expands to more than ${MAX_ZIP / 1024 / 1024} MB")
                    }
                    files[name] = bytes
                }
            }
            val manifestBytes = files["manifest.json"] ?: throw ExtensionException("no manifest.json at the root of the package")
            val manifest = runCatching { Manifest.parse(manifestBytes.decodeToString()) }
                .getOrElse { throw ExtensionException("manifest.json: ${it.message?.lineSequence()?.firstOrNull()}") }
            manifest.problems().takeIf { it.isNotEmpty() }?.let {
                throw ExtensionException("manifest.json: " + it.joinToString("; "))
            }
            val script = files[manifest.main] ?: throw ExtensionException("${manifest.main} (main) is not in the package")
            if (script.size > MAX_SCRIPT) throw ExtensionException("${manifest.main} larger than 1 MB")
            val iconName = manifest.icon ?: "icon.png"
            if (manifest.icon != null && iconName !in files) throw ExtensionException("$iconName (icon) is not in the package")
            val icon = files[iconName]?.also { if (it.size > MAX_ICON) throw ExtensionException("$iconName larger than 256 KB") }
            (files.keys - KEPT - manifest.main - iconName).takeIf { it.isNotEmpty() }?.let {
                throw ExtensionException("files not used in the package: ${it.joinToString()}")
            }
            return ExtensionPackage(manifest, script.decodeToString(), icon, sha256(zip))
        }

        fun packFiles(files: Map<String, ByteArray>): ByteArray {
            val manifestBytes = files["manifest.json"] ?: throw ExtensionException("no manifest.json at the root of the repository")
            val manifest = runCatching { Manifest.parse(manifestBytes.decodeToString()) }
                .getOrElse { throw ExtensionException("manifest.json: ${it.message?.lineSequence()?.firstOrNull()}") }
            val names = (listOf("manifest.json", manifest.main) + listOfNotNull(manifest.icon) + KEPT.filter { it in files }).distinct()
            return zip(names.associateWith { files[it] ?: throw ExtensionException("$it is missing in the repository") })
        }

        private fun zip(files: Map<String, ByteArray>): ByteArray {
            val out = ByteArrayOutputStream()
            ZipOutputStream(out).use { z ->
                for ((name, bytes) in files) {
                    z.putNextEntry(ZipEntry(name).apply { time = 315532800000L })
                    z.write(bytes)
                    z.closeEntry()
                }
            }
            return out.toByteArray()
        }

        fun sha256(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

        private fun ZipInputStream.readLimited(limit: Int): ByteArray {
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (true) {
                val n = read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                if (out.size() > limit) break
            }
            return out.toByteArray()
        }
    }
}
