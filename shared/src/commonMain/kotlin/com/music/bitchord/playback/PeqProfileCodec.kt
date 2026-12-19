package com.music.bitchord.playback

import kotlin.math.abs
import kotlin.math.round

/**
 * AutoEQ / Equalizer APO `.txt` and UMtify JSON PEQ profile codec.
 *
 * Parsing never throws: malformed input comes back as [PeqParseResult.error]
 * with the offending line named, values outside [PeqLimits] are clamped, and
 * anything beyond [PeqLimits.MAX_BANDS] bands is truncated with a warning.
 * Pure common code, so the same parser serves import, persistence and tests.
 */
data class PeqParseResult(
    val profile: PeqProfile? = null,
    val error: String? = null,
    val warnings: List<String> = emptyList(),
    /** True when the source carried its own preamp (AutoEQ `Preamp:` line). */
    val hasExplicitPreamp: Boolean = false,
) {
    val isSuccess: Boolean get() = profile != null && error == null
}

object PeqProfileCodec {

    /** Parses either format, detected from the first non-space character. */
    fun parse(text: String, fallbackName: String = "Imported PEQ"): PeqParseResult {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return PeqParseResult(error = "The profile is empty.")
        return if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            parseJson(trimmed, fallbackName)
        } else {
            parseAutoEqTxt(trimmed, fallbackName)
        }
    }

    // ---- AutoEQ / Equalizer APO .txt ---------------------------------------

    fun parseAutoEqTxt(text: String, fallbackName: String = "Imported PEQ"): PeqParseResult {
        var preampDb = 0f
        var hasExplicitPreamp = false
        val bands = mutableListOf<PeqBand>()
        val warnings = mutableListOf<String>()
        var clamped = false

        text.lines().forEachIndexed { index, rawLine ->
            val lineNumber = index + 1
            val line = rawLine.substringBefore('#').substringBefore(';').trim()
            if (line.isEmpty()) return@forEachIndexed
            val lower = line.lowercase()
            when {
                lower.startsWith("preamp") -> {
                    val value = PREAMP_REGEX.find(line)?.groupValues?.getOrNull(1)?.toFloatOrNull()
                        ?: return PeqParseResult(
                            error = "Line $lineNumber: could not read the preamp value.",
                        )
                    preampDb = value
                    hasExplicitPreamp = true
                }
                lower.startsWith("graphiceq") -> return PeqParseResult(
                    error = "Line $lineNumber: GraphicEQ profiles are not parametric; " +
                        "export the ParametricEQ (.txt) profile from AutoEQ instead.",
                )
                lower.startsWith("filter") -> {
                    val match = FILTER_REGEX.find(line) ?: return PeqParseResult(
                        error = "Line $lineNumber: expected " +
                            "\"Filter N: ON PK Fc 105 Hz Gain -3.1 dB Q 0.70\".",
                    )
                    val enabled = match.groupValues[1].equals("on", ignoreCase = true)
                    val type = filterKindForCode(match.groupValues[2])
                        ?: return PeqParseResult(
                            error = "Line $lineNumber: unknown filter type " +
                                "\"${match.groupValues[2]}\".",
                        )
                    val rest = match.groupValues[3]
                    val frequency = numberAfter(FC_REGEX, rest)
                        ?: return PeqParseResult(
                            error = "Line $lineNumber: filter is missing its Fc frequency.",
                        )
                    val gain = numberAfter(GAIN_REGEX, rest) ?: 0f
                    val q = numberAfter(Q_REGEX, rest) ?: 0.707f
                    val band = PeqBand(enabled, frequency, gain, q, type)
                    if (band.clamped() != band) clamped = true
                    bands += band.clamped()
                }
                else -> Unit // Headers and other APO directives are not ours to judge.
            }
        }

        if (bands.isEmpty()) {
            return PeqParseResult(error = "No Filter lines found in this profile.")
        }
        if (bands.size > PeqLimits.MAX_BANDS) {
            warnings += "Profile has ${bands.size} bands; only the first " +
                "${PeqLimits.MAX_BANDS} were imported."
        }
        if (clamped) warnings += "Some values were clamped to UMtify's PEQ limits."
        val profile = PeqProfile(
            name = fallbackName.trim().ifBlank { "Imported PEQ" },
            preampDb = preampDb,
            bands = bands.take(PeqLimits.MAX_BANDS),
        ).clamped()
        return PeqParseResult(profile, warnings = warnings, hasExplicitPreamp = hasExplicitPreamp)
    }

    /**
     * The single preamp an APO `.txt` must carry: user preamp plus auto
     * make-up folded together. Unclamped — callers check
     * [txtPreampWouldClamp] and warn rather than silently dropping
     * attenuation past [PeqLimits.MIN_PREAMP_DB].
     */
    fun foldedPreampDb(profile: PeqProfile): Float {
        val user = profile.userPreampDb
        val makeup = profile.autoMakeUpEnabled
        return if (user != null && makeup != null) {
            user + if (makeup) peqCurve(profile.bands, autoMakeup = true).preampDb else 0f
        } else {
            profile.preampDb
        }
    }

    /** True when folding for `.txt` export would clamp and lose attenuation. */
    fun txtPreampWouldClamp(profile: PeqProfile): Boolean {
        val folded = foldedPreampDb(profile)
        return folded < PeqLimits.MIN_PREAMP_DB || folded > PeqLimits.MAX_PREAMP_DB
    }

    fun toAutoEqTxt(profile: PeqProfile): String {
        val clamped = profile.clamped()
        val folded = foldedPreampDb(clamped)
            .coerceIn(PeqLimits.MIN_PREAMP_DB, PeqLimits.MAX_PREAMP_DB)
        return buildString {
            appendLine("# UMtify PEQ profile: ${clamped.name}")
            appendLine("Preamp: ${formatNumber(folded, 2)} dB")
            clamped.bands.forEachIndexed { index, band ->
                append("Filter ${index + 1}: ${if (band.enabled) "ON" else "OFF"} ")
                append("${band.type.autoEqCode} Fc ${formatNumber(band.frequencyHz, 1)} Hz ")
                append("Gain ${formatNumber(band.gainDb, 2)} dB ")
                appendLine("Q ${formatNumber(band.q, 2)}")
            }
        }
    }

    // ---- JSON ---------------------------------------------------------------

    fun parseJson(text: String, fallbackName: String = "Imported PEQ"): PeqParseResult {
        val trimmed = text.trim()
        if (trimmed.startsWith("[")) {
            val profiles = parseProfilesJson(trimmed)
            val first = profiles.firstOrNull()
                ?: return PeqParseResult(error = "No PEQ profile found in this JSON.")
            // Bands-only array (no preamp fields) behaves like a bands-only
            // object: no explicit preamp, so auto make-up stays in charge.
            val firstText = splitTopLevelObjects(trimmed).firstOrNull().orEmpty()
            val hasExplicit = first.userPreampDb == null && first.autoMakeUpEnabled == null &&
                PREAMP_FIELD_REGEX.containsMatchIn(firstText)
            return PeqParseResult(
                profile = first,
                warnings = if (profiles.size > 1) {
                    listOf("JSON holds ${profiles.size} profiles; imported the first.")
                } else {
                    emptyList()
                },
                hasExplicitPreamp = hasExplicit,
            )
        }
        val profile = profileFromJsonObject(trimmed, fallbackName)
            ?: return PeqParseResult(
                error = "Could not read a PEQ profile from this JSON. Expected " +
                    "{\"name\":…, \"preampDb\":…, \"bands\":[{\"type\":\"PK\",…}]}.",
            )
        // Lossless UMtify JSON carries userPreampDb/autoMakeUpEnabled; its
        // preampDb is only the folded value for older readers, not explicit.
        val hasPreamp = profile.userPreampDb == null && profile.autoMakeUpEnabled == null &&
            PREAMP_FIELD_REGEX.containsMatchIn(trimmed)
        return PeqParseResult(profile, hasExplicitPreamp = hasPreamp)
    }

    fun toJson(profile: PeqProfile): String {
        val clamped = profile.clamped()
        return buildString {
            appendLine("{")
            appendLine("  \"name\": \"${escapeJson(clamped.name)}\",")
            // preampDb is the folded value for older readers; the lossless
            // pair below is what current UMtify applies.
            val folded = foldedPreampDb(clamped)
                .coerceIn(PeqLimits.MIN_PREAMP_DB, PeqLimits.MAX_PREAMP_DB)
            appendLine("  \"preampDb\": ${formatNumber(folded, 2)},")
            clamped.userPreampDb?.let {
                appendLine("  \"userPreampDb\": ${formatNumber(it, 2)},")
            }
            clamped.autoMakeUpEnabled?.let {
                appendLine("  \"autoMakeUpEnabled\": $it,")
            }
            appendLine("  \"bands\": [")
            clamped.bands.forEachIndexed { index, band ->
                val comma = if (index == clamped.bands.lastIndex) "" else ","
                appendLine(
                    "    {\"enabled\": ${band.enabled}, \"type\": \"${band.type.autoEqCode}\", " +
                        "\"frequencyHz\": ${formatNumber(band.frequencyHz, 1)}, " +
                        "\"gainDb\": ${formatNumber(band.gainDb, 2)}, " +
                        "\"q\": ${formatNumber(band.q, 3)}}$comma",
                )
            }
            appendLine("  ]")
            append("}")
        }
    }

    /** Persistence form for the saved-preset list: a JSON array of profiles. */
    fun profilesToJson(profiles: List<PeqProfile>): String =
        profiles.joinToString(prefix = "[", postfix = "]", separator = ",") { toJson(it) }

    fun parseProfilesJson(text: String): List<PeqProfile> {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return emptyList()
        val objects = if (trimmed.startsWith("[")) {
            splitTopLevelObjects(trimmed)
        } else {
            listOf(trimmed)
        }
        return objects.mapNotNull { profileFromJsonObject(it, "PEQ") }
    }

    private fun profileFromJsonObject(text: String, fallbackName: String): PeqProfile? {
        val bandsText = bandsArrayText(text) ?: return null
        val bandObjects = splitTopLevelObjects(bandsText)
        if (bandObjects.isEmpty()) return null
        val bands = bandObjects.map { obj ->
            val typeCode = stringField(obj, "type") ?: stringField(obj, "filterType") ?: "PK"
            val type = filterKindForCode(typeCode) ?: return null
            val frequency = numberField(obj, "frequencyHz") ?: numberField(obj, "freq")
                ?: numberField(obj, "fc") ?: return null
            PeqBand(
                enabled = booleanField(obj, "enabled") ?: booleanField(obj, "on") ?: true,
                frequencyHz = frequency,
                gainDb = numberField(obj, "gainDb") ?: numberField(obj, "gain") ?: 0f,
                q = numberField(obj, "q") ?: 0.707f,
                type = type,
            ).clamped()
        }
        val name = stringField(text, "name")?.trim()?.ifBlank { null } ?: fallbackName
        val preamp = numberField(text, "preampDb") ?: numberField(text, "preamp") ?: 0f
        val userPreamp = numberField(text, "userPreampDb")
        val autoMakeup = booleanField(text, "autoMakeUpEnabled")
            ?: booleanField(text, "autoMakeupEnabled")
        return PeqProfile(
            name = name,
            preampDb = preamp,
            bands = bands.take(PeqLimits.MAX_BANDS),
            userPreampDb = userPreamp,
            autoMakeUpEnabled = autoMakeup,
        ).clamped()
    }

    /** The `[...]` following `"bands"`, bracket-matched outside strings. */
    private fun bandsArrayText(text: String): String? {
        val keyIndex = text.indexOf("\"bands\"")
        if (keyIndex < 0) return null
        val start = text.indexOf('[', keyIndex)
        if (start < 0) return null
        var depth = 0
        var inString = false
        var escaped = false
        for (i in start until text.length) {
            val c = text[i]
            when {
                escaped -> escaped = false
                c == '\\' && inString -> escaped = true
                c == '"' -> inString = !inString
                !inString && c == '[' -> depth++
                !inString && c == ']' -> {
                    depth--
                    if (depth == 0) return text.substring(start, i + 1)
                }
            }
        }
        return null
    }

    /** Top-level `{...}` objects in [text], string- and nesting-aware. */
    private fun splitTopLevelObjects(text: String): List<String> {
        val objects = mutableListOf<String>()
        var depth = 0
        var start = -1
        var inString = false
        var escaped = false
        for (i in text.indices) {
            val c = text[i]
            when {
                escaped -> escaped = false
                c == '\\' && inString -> escaped = true
                c == '"' -> inString = !inString
                !inString && c == '{' -> {
                    if (depth == 0) start = i
                    depth++
                }
                !inString && c == '}' -> {
                    depth--
                    if (depth == 0 && start >= 0) {
                        objects += text.substring(start, i + 1)
                        start = -1
                    }
                }
            }
        }
        return objects
    }

    private fun stringField(obj: String, field: String): String? {
        val match = Regex("\"$field\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"").find(obj) ?: return null
        return unescapeJson(match.groupValues[1])
    }

    private fun numberField(obj: String, field: String): Float? =
        Regex("\"$field\"\\s*:\\s*(-?[0-9]+(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?)")
            .find(obj)?.groupValues?.getOrNull(1)?.toFloatOrNull()

    private fun booleanField(obj: String, field: String): Boolean? =
        Regex("\"$field\"\\s*:\\s*(true|false)", RegexOption.IGNORE_CASE)
            .find(obj)?.groupValues?.getOrNull(1)?.equals("true", ignoreCase = true)

    private fun numberAfter(regex: Regex, text: String): Float? =
        regex.find(text)?.groupValues?.getOrNull(1)?.toFloatOrNull()

    private fun escapeJson(value: String): String = buildString {
        for (c in value) {
            when (c) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(c)
            }
        }
    }

    private fun unescapeJson(value: String): String {
        if ('\\' !in value) return value
        return buildString {
            var i = 0
            while (i < value.length) {
                val c = value[i]
                if (c == '\\' && i + 1 < value.length) {
                    when (val next = value[i + 1]) {
                        'n' -> append('\n')
                        'r' -> append('\r')
                        't' -> append('\t')
                        '"' -> append('"')
                        '\\' -> append('\\')
                        '/' -> append('/')
                        else -> append(next)
                    }
                    i += 2
                } else {
                    append(c)
                    i++
                }
            }
        }
    }

    /** Locale-free fixed-point formatting with trailing zeros trimmed. */
    internal fun formatNumber(value: Float, decimals: Int): String {
        if (!value.isFinite()) return "0"
        val factor = when (decimals) {
            1 -> 10.0
            3 -> 1_000.0
            else -> 100.0
        }
        val scaled = round(abs(value.toDouble()) * factor).toLong()
        val whole = (scaled / factor).toLong()
        var fraction = (scaled % factor.toLong()).toString()
            .padStart(decimals, '0').trimEnd('0')
        if (fraction.isEmpty()) fraction = "0"
        val sign = if (value < 0f && scaled != 0L) "-" else ""
        return "$sign$whole.$fraction"
    }

    private const val NUMBER = """(-?[0-9]+(?:\.[0-9]+)?)"""
    private val PREAMP_REGEX = Regex("""(?i)preamp\s*:\s*$NUMBER""")
    private val FILTER_REGEX = Regex("""(?i)filter\s*\d*\s*:\s*(on|off)\s+([a-z]+)\b(.*)""")
    private val FC_REGEX = Regex("""(?i)\bfc\s*$NUMBER""")
    private val GAIN_REGEX = Regex("""(?i)\bgain\s*$NUMBER""")
    private val Q_REGEX = Regex("""(?i)\bq\s*$NUMBER""")
    private val PREAMP_FIELD_REGEX = Regex(""""preamp(Db)?"\s*:""")
}

/** Equalizer APO type code for this shape, as AutoEQ writes it. */
val FilterKind.autoEqCode: String
    get() = when (this) {
        FilterKind.BELL -> "PK"
        FilterKind.LOW_SHELF -> "LS"
        FilterKind.HIGH_SHELF -> "HS"
        FilterKind.LOW_PASS -> "LP"
        FilterKind.HIGH_PASS -> "HP"
        FilterKind.NOTCH -> "NO"
    }

/** Accepts APO codes (PK/PEQ, LS/LSC, HS/HSC, LP/LPQ, HP/HPQ, NO) and names. */
fun filterKindForCode(code: String): FilterKind? = when (code.trim().uppercase()) {
    "PK", "PEQ", "BELL", "PEAKING" -> FilterKind.BELL
    "LS", "LSC", "LOW_SHELF", "LOWSHELF" -> FilterKind.LOW_SHELF
    "HS", "HSC", "HIGH_SHELF", "HIGHSHELF" -> FilterKind.HIGH_SHELF
    "LP", "LPQ", "LOW_PASS", "LOWPASS" -> FilterKind.LOW_PASS
    "HP", "HPQ", "HIGH_PASS", "HIGHPASS" -> FilterKind.HIGH_PASS
    "NO", "NOTCH" -> FilterKind.NOTCH
    else -> null
}
