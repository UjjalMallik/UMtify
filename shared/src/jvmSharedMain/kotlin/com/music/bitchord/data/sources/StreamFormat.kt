package com.music.bitchord.data.sources

import java.util.Locale

/**
 * What a source is about to hand the decoder, as far as the source will say.
 *
 * Every field is nullable because most of them are genuinely unknown until the
 * bytes arrive: a server that reports "flac" rarely reports the bit depth with
 * it, and one that reports a bitrate is usually describing a transcode it has
 * not performed yet. Nothing here is inferred — a null means "not stated", and
 * the player reports the decoder's own numbers over these once it has them.
 * The two are worth comparing rather than merging, because a source claiming
 * 24/192 and a sink running at 16/48 is exactly the failure this feature is
 * most likely to hide.
 */
data class StreamFormat(
    /** Container/codec as the source names it, lowercased: `flac`, `opus`, `mp3`. */
    val codec: String? = null,
    val kbps: Int? = null,
    val sampleRateHz: Int? = null,
    val bitDepth: Int? = null,
    /**
     * Exact byte size of this candidate's file when the source stated
     * one (extension `sizeBytes`/`sizeHint`, a probed Content-Length).
     * Carried so playback telemetry can derive the real compressed
     * bitrate (size × 8 / duration) for the exact stream being
     * played instead of reporting Unknown while the format picker —
     * which probes the same URL — already knows it. Null = unstated,
     * never estimated.
     */
    val sizeBytes: Long? = null,
) {
    /**
     * Whether this is a bit-exact copy of the master the source holds.
     *
     * Decided on the codec alone. A lossless codec at any bitrate is lossless;
     * a lossy one at any bitrate is not, and no sample rate rescues it — a
     * 192kHz Opus stream is still Opus. Unknown codec means unknown, not false,
     * so callers that care have to say what they want done about it.
     */
    val isLossless: Boolean?
        get() = normalizedCodec?.let { it in LOSSLESS_CODECS }

    /**
     * Dolby Atmos: E-AC-3 JOC or AC-4. This is immersive, but not lossless.
     * Plain E-AC-3 is *not* Atmos — it is Dolby Digital Plus, a channel bed
     * with no object layer — and must never be badged or gated as Atmos.
     */
    val isDolbyAtmos: Boolean
        get() = normalizedCodec in DOLBY_ATMOS_CODECS

    /** Plain E-AC-3 (Dolby Digital Plus): immersive-adjacent, not Atmos. */
    val isDolbyDigitalPlus: Boolean
        get() = normalizedCodec in DOLBY_DIGITAL_PLUS_CODECS

    /**
     * The codec as comparisons see it: providers spell it `FLAC`,
     * `audio/flac` and ` flac ` as readily as `flac`, and a
     * case-sensitive membership test read every one of those as
     * lossy — a working FLAC candidate discarded for its spelling.
     */
    val normalizedCodec: String?
        get() = codec?.trim()?.lowercase(Locale.ROOT)
            ?.substringBefore(';')
            ?.substringAfterLast('/')
            ?.removePrefix("x-")
            ?.replace('_', '-')
            ?.ifBlank { null }

    /** "24-bit · 192 kHz", "FLAC", "320 kbps" — whichever parts are known. */
    val summary: String
        get() = if (isDolbyAtmos) "Dolby Atmos" else listOfNotNull(
            if (isDolbyDigitalPlus) "Dolby Digital Plus" else null,
            codec?.uppercase(Locale.ROOT)?.takeUnless { isDolbyDigitalPlus },
            bitDepth?.let { "$it-bit" },
            sampleRateHz?.let { "${"%.1f".format(Locale.ROOT, it / 1000f).removeSuffix(".0")} kHz" },
            kbps?.takeIf { isLossless != true }?.let { "$it kbps" },
        ).joinToString(" · ").ifEmpty { "Unknown format" }

    private companion object {
        // "lossless" is a claimed-lossless rendition whose codec
        // was never stated (an extension answering format:
        // "lossless"/"hi-res"): lossless for tier purposes, but it
        // must never be relabelled FLAC — summary reads LOSSLESS.
        val LOSSLESS_CODECS = setOf(
            "flac", "alac", "wav", "aiff", "ape", "wv", "dsf", "dff", "lossless",
        )
        val DOLBY_ATMOS_CODECS = setOf("eac3-joc", "ec3-joc", "dolby-atmos", "ac4", "ac-4")
        val DOLBY_DIGITAL_PLUS_CODECS = setOf("eac3", "ec-3", "ec3")
    }
}

/**
 * The one truthful display name for a stream's source, shared by the
 * format picker, the Stats-for-nerds pill and Audio Pipeline so the
 * three can never disagree.
 *
 * A source's name is not a quality claim about the rendition it just
 * handed over: an extension literally named "Lossless FLAC" can return
 * a lossy M4A/AAC file (its upstream is JioSaavn), and stamping its
 * name verbatim put the words "Lossless FLAC" on a 338 kbps AAC row.
 * So on a known-lossy rendition the format words are stripped from
 * the label — "Lossless FLAC · JioSaavn" displays as "JioSaavn",
 * "Lossless FLAC (Qobuz)" as "Qobuz", and a label that is only format
 * words ("Lossless FLAC", "Hi-Res FLAC", truncated "Lossless FLA…")
 * falls back to [fallback] ("Extension" in the picker, "Unknown" in
 * the pill — never a fabricated provider). A genuine lossless
 * rendition keeps its name verbatim: "Lossless FLAC · NetEase" on a
 * FLAC row is correct, and an unknown codec is not stripped on
 * suspicion. Display only: source identity for dedupe, diagnostics
 * and the Sources screen keeps the raw name and config id.
 */
object SourceLabels {

    private val FORMAT_WORDS = setOf(
        "lossless", "flac", "alac", "wav", "aiff", "ape", "hi", "res",
        "hires", "hi-res", "m4a", "mp4", "aac", "mp3", "opus", "ogg", "vorbis",
        "16-bit", "24-bit", "16", "24", "bit", "high", "quality",
    )

    fun displaySourceName(
        raw: String?,
        isLossless: Boolean?,
        fallback: String? = null,
    ): String? {
        // "Unknown" is the absence of a provider, never a provider:
        // a stale recorded "Unknown" must not outrank the fallback
        // (or the URL-host provider [resolveDisplaySourceName] finds).
        val name = raw?.trim()
            ?.takeIf { it.isNotBlank() && !it.equals("unknown", ignoreCase = true) }
            ?: return fallback
        if (isLossless != false) return name
        val cleaned = name
            .split('·', '•', '|')
            .map { segment -> stripFormatWords(segment.trim()) }
            .filter { it.isNotBlank() }
        return cleaned.joinToString(" · ").ifBlank { fallback ?: "Extension" }
    }

    fun displaySourceName(
        raw: String?,
        format: StreamFormat?,
        fallback: String? = null,
    ): String? = displaySourceName(raw, format?.isLossless, fallback)

    /**
     * The provider a stream URL's host positively identifies, or
     * null when the host says nothing. This is metadata the
     * candidate already carries: a JioSaavn CDN URL
     * (`aac.saavncdn.com/…_320.mp4`) is a JioSaavn AAC rendition
     * whatever the extension/addon that handed it over calls
     * itself ("Lossless FLAC"), and blanking that to "Unknown"
     * because the *label* was only format words threw away a fact
     * in hand. Host-suffix matched, so a lookalike path or query
     * parameter cannot mint a provider.
     */
    fun providerFromUrl(url: String?): String? {
        val host = url?.trim()?.lowercase(Locale.ROOT)
            ?.substringAfter("://", missingDelimiterValue = "")
            ?.substringBefore('/')
            ?.substringAfterLast('@')
            ?.substringBefore(':')
            ?.takeIf { it.isNotBlank() }
            ?: return null
        fun isHost(domain: String) = host == domain || host.endsWith(".$domain")
        return when {
            isHost("saavncdn.com") || isHost("jiosaavn.com") -> "JioSaavn"
            isHost("archive.org") -> "Archive.org"
            isHost("jamendo.com") -> "Jamendo"
            isHost("soundcloud.com") || isHost("sndcdn.com") -> "SoundCloud"
            isHost("googlevideo.com") || isHost("youtube.com") -> "YouTube"
            else -> null
        }
    }

    /**
     * The display name for one candidate, from every piece of
     * metadata it carries — stated source/provider name, its
     * codec's lossiness, and its URL host — so the name never
     * blanks to "Unknown" while any of those names a provider.
     *
     * Built-in JioSaavn reads "JioSaavn"; the same rendition
     * handed over by an extension/addon reads "JioSaavn (Ext)",
     * the standing convention that keeps the two rows distinct.
     * A lossy rendition's format words are stripped first (see
     * [displaySourceName]): "Lossless FLAC · JioSaavn" from an
     * extension is "JioSaavn (Ext)", a bare "Lossless FLAC" over
     * a saavncdn URL is still "JioSaavn (Ext)", and only a
     * candidate with no provider anywhere falls to [fallback].
     * A genuine lossless rendition keeps its name verbatim.
     */
    fun resolveDisplaySourceName(
        raw: String?,
        isLossless: Boolean?,
        url: String? = null,
        fromExtension: Boolean = false,
        fallback: String? = null,
    ): String? {
        val provider = providerFromUrl(url)
        // A saavncdn/jiosaavn host is an AAC rendition by
        // construction; a "Lossless FLAC" claim over it is the
        // extension's name, not this file's quality, so the host
        // provider wins over format words even if a stale claim
        // called the candidate lossless.
        if (provider == "JioSaavn") {
            return if (fromExtension) "JioSaavn (Ext)" else "JioSaavn"
        }
        val sanitized = displaySourceName(raw, isLossless, fallback = null)
            ?.takeIf { it.isNotBlank() && it != "Extension" }
        val base = sanitized ?: provider ?: return fallback
        val strippedFormatWords = isLossless == false &&
            sanitized != null && sanitized != raw?.trim()
        return if (fromExtension && strippedFormatWords &&
            !base.endsWith("(Ext)")
        ) {
            "$base (Ext)"
        } else {
            base
        }
    }

    /**
     * Codec family for matching a candidate's stated codec
     * against the decoder's measured one. Containers name their
     * usual contents here — `mp4`/`m4a`/`mp4a-latm` are the AAC
     * family (JioSaavn's `_320.mp4` decodes as AAC; treating
     * `mp4` as its own family is what blanked its source name to
     * "Unknown" in the pill), and `wav`/`aiff` decode as raw PCM.
     * A stated ALAC/FLAC keeps its own family, so an ALAC
     * candidate never matches an AAC measurement.
     */
    fun codecFamily(codec: String?): String? {
        val c = codec?.trim()?.lowercase(Locale.ROOT)
            ?.substringBefore(';')
            ?.substringAfterLast('/')
            ?.removePrefix("x-")
            ?.replace('_', '-')
            ?.takeIf { it.isNotBlank() }
            ?: return null
        return when {
            c.contains("alac") -> "alac"
            c.contains("flac") -> "flac"
            c == "wav" || c == "aiff" || c == "raw" || c == "pcm" -> "pcm"
            c.contains("mp4a") || c == "m4a" || c == "mp4" ||
                c.contains("aac") -> "aac"
            c.contains("opus") -> "opus"
            c.contains("mpeg") || c == "mp3" -> "mp3"
            c.contains("vorbis") -> "vorbis"
            c == "ac4" || c == "ac-4" -> "ac4"
            c.contains("eac3") || c.contains("ec3") -> "eac3"
            c.startsWith("dsd") || c == "dsf" || c == "dff" -> "dsd"
            else -> c
        }
    }

    /** Whether two codec spellings positively name the same family. */
    fun codecFamiliesMatch(a: String?, b: String?): Boolean {
        val familyA = codecFamily(a) ?: return false
        val familyB = codecFamily(b) ?: return false
        return familyA == familyB
    }

    /**
     * Whether a codec/mime names a lossless format — codec truth
     * alone, with no bitrate floor. A quiet, sparse FLAC can
     * legitimately compress under 450 kbps; a `>= 450` gate on
     * top of a stated FLAC/ALAC/WAV codec reclassifies that
     * genuine lossless stream as lossy (and strips its source
     * label and badge with it). Bitrate may expose a *mislabeled*
     * claim whose codec was never stated; it never overrules a
     * stated lossless codec or the decoder's lossless mime.
     */
    fun isLosslessCodecOrMime(codecOrMime: String?): Boolean {
        val c = codecOrMime?.trim()?.lowercase(Locale.ROOT)
            ?.substringBefore(';')
            ?.substringAfterLast('/')
            ?.removePrefix("x-")
            ?.replace('_', '-')
            ?.takeIf { it.isNotBlank() }
            ?: return false
        return c in setOf(
            "flac", "alac", "wav", "aiff", "ape", "wv", "dsf", "dff", "raw",
            "lossless",
        ) || c.startsWith("dsd")
    }

    /** One label segment with format words stripped wherever they sit. */
    private fun stripFormatWords(segment: String): String {
        // "Lossless FLAC (Qobuz)": the parenthetical is the upstream.
        val paren = Regex("\\(([^)]+)\\)").find(segment)
        val outsideParen = segment.replace(Regex("\\([^)]*\\)"), " ").trim()
        if (paren != null && stripTokens(outsideParen).isBlank()) {
            return stripFormatWords(paren.groupValues[1].trim())
        }
        return stripTokens(segment)
    }

    private fun stripTokens(text: String): String {
        // Format words anywhere in the segment, not only at the
        // ends: "NetEase Lossless FLAC" and "Qobuz Hi-Res" on a
        // lossy rendition kept their quality words mid-name when
        // only the ends were stripped, and a lossy row must never
        // show Lossless FLAC / Hi-Res / Lossless in picker, pill
        // or pipeline. What remains is the provider.
        val tokens = text.split(Regex("\\s+"))
            .filter { token ->
                token.isNotBlank() &&
                    !token.split('-', '/').all { isFormatWord(it) }
            }
        return tokens.joinToString(" ")
            .trim(' ', '·', '•', '|', '-', '–', '—')
    }

    private fun isFormatWord(token: String): Boolean {
        val word = token.lowercase(Locale.ROOT)
            .trim('.', ',', ':', ';', '(', ')', '…')
            .removeSuffix("...")
        if (word in FORMAT_WORDS) return true
        // A truncated format word ("Lossless FLA…" past the
        // provider cap) is still a format word, not a provider.
        return word.length >= 3 &&
            FORMAT_WORDS.any { it.length > word.length && it.startsWith(word) }
    }
}
