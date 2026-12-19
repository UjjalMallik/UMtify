package com.music.bitchord

import com.music.bitchord.ui.components.SUPPORTED_LANGUAGES
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Every language the app offers must translate every key in values/strings.xml. A missing key
 * doesn't crash, it silently falls back to English mid-screen, so this catches it at test time.
 */
@RunWith(Parameterized::class)
class LocaleStringsTest(private val tag: String) {

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun locales(): List<String> = SUPPORTED_LANGUAGES.map { it.tag }.filter { it != "en" }

        private val resDir: File by lazy {
            val projectRoot = File(".").canonicalFile
            if (File(projectRoot, "app/src/main/res").exists()) {
                File(projectRoot, "app/src/main/res")
            } else {
                File(projectRoot, "src/main/res")
            }
        }

        private fun parse(file: File): Document =
            DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)

        /** Keys that need translating: `translatable="false"` entries are excluded. */
        private fun translatableKeys(doc: Document): Set<String> {
            val keys = mutableSetOf<String>()
            for (tagName in listOf("string", "plurals", "string-array")) {
                val nodes = doc.getElementsByTagName(tagName)
                for (i in 0 until nodes.length) {
                    val element = nodes.item(i) as Element
                    if (element.getAttribute("translatable") == "false") continue
                    val name = element.getAttribute("name")
                    if (name.isNotEmpty()) keys.add(name)
                }
            }
            return keys
        }

        private val baseKeys: Set<String> by lazy {
            translatableKeys(parse(File(resDir, "values/strings.xml")))
        }

        /** String key -> raw value, for format-specifier parity checks. */
        private fun stringValues(doc: Document): Map<String, String> {
            val values = mutableMapOf<String, String>()
            val nodes = doc.getElementsByTagName("string")
            for (i in 0 until nodes.length) {
                val element = nodes.item(i) as Element
                val name = element.getAttribute("name")
                if (name.isNotEmpty()) values[name] = element.textContent.orEmpty()
            }
            return values
        }

        private val baseValues: Map<String, String> by lazy {
            stringValues(parse(File(resDir, "values/strings.xml")))
        }

        private val FORMAT_SPECIFIER = Regex("%(?:\\d+\\$)?[dsf]|%%")

        /**
         * App language tags are BCP-47 (`zh-CN` / `zh-TW`) while Android
         * resource directories use `-r` regions (`values-zh`, `values-zh-rTW`).
         * Mirrors what Android resolves at runtime: Simplified is the bare
         * `zh` catalogue, Traditional is `zh-rTW`.
         */
        internal fun tagToQualifier(tag: String): String = when (tag) {
            "zh-CN" -> "zh"
            "zh-TW" -> "zh-rTW"
            else -> tag
        }
    }

    @Test
    fun strings_containsAllBaseKeys() {
        val qualifier = tagToQualifier(tag)
        val localeFile = File(resDir, "values-$qualifier/strings.xml")
        assertTrue("values-$qualifier/strings.xml must exist (for language tag $tag)", localeFile.exists())

        val missingKeys = baseKeys - translatableKeys(parse(localeFile))
        assertTrue(
            "values-$qualifier/strings.xml (language $tag) is missing ${missingKeys.size} keys from values/strings.xml: $missingKeys",
            missingKeys.isEmpty(),
        )
    }

    /**
     * The 3D Surround / Spatial / pipeline strings carry format
     * arguments (mode, intensity, bypass reason); a translation that
     * drops or reorders them crashes or mislabels at runtime, which
     * key presence alone cannot catch.
     */
    @Test
    fun surroundSpatialPipelineStrings_formatSpecifiersMatchBase() {
        val qualifier = tagToQualifier(tag)
        val localeValues = stringValues(parse(File(resDir, "values-$qualifier/strings.xml")))
        val prefixes = listOf("equalizer_3d_surround", "spatial_audio", "pipeline_")
        val mismatched = baseValues.entries
            .filter { (key, _) -> prefixes.any { key.startsWith(it) } }
            .filter { (key, base) ->
                val locale = localeValues[key] ?: return@filter false
                FORMAT_SPECIFIER.findAll(base).map { it.value }.toList() !=
                    FORMAT_SPECIFIER.findAll(locale).map { it.value }.toList()
            }
            .map { it.key }
        assertTrue(
            "values-$qualifier/strings.xml format specifiers differ from base for: $mismatched",
            mismatched.isEmpty(),
        )
    }
}
