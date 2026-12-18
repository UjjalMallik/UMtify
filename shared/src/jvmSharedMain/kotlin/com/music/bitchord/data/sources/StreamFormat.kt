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

    /** Dolby Atmos carried in E-AC-3 JOC. This is immersive, but not lossless. */
    val isDolbyAtmos: Boolean
        get() = normalizedCodec in DOLBY_ATMOS_CODECS

    /**
     * The codec as comparisons see it: providers spell it `FLAC`,
     * `audio/flac` and ` flac ` as readily as `flac`, and a
     * case-sensitive membership test read every one of those as
     * lossy — a working FLAC candidate discarded for its spelling.
     */
    val normalizedCodec: String?
        get() = codec?.trim()?.lowercase(Locale.ROOT)
            ?.substringAfterLast('/')
            ?.removePrefix("x-")
            ?.ifBlank { null }

    /** "24-bit · 192 kHz", "FLAC", "320 kbps" — whichever parts are known. */
    val summary: String
        get() = if (isDolbyAtmos) "Dolby Atmos" else listOfNotNull(
            codec?.uppercase(Locale.ROOT),
            bitDepth?.let { "$it-bit" },
            sampleRateHz?.let { "${"%.1f".format(Locale.ROOT, it / 1000f).removeSuffix(".0")} kHz" },
            kbps?.takeIf { isLossless != true }?.let { "$it kbps" },
        ).joinToString(" · ").ifEmpty { "Unknown format" }

    private companion object {
        val LOSSLESS_CODECS = setOf("flac", "alac", "wav", "aiff", "ape", "wv", "dsf", "dff")
        val DOLBY_ATMOS_CODECS = setOf("eac3-joc", "ec3-joc", "dolby-atmos")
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
        "hires", "hi-res", "m4a", "aac", "mp3", "opus", "ogg", "vorbis",
        "16-bit", "24-bit", "16", "24", "bit", "high", "quality",
    )

    fun displaySourceName(
        raw: String?,
        isLossless: Boolean?,
        fallback: String? = null,
    ): String? {
        val name = raw?.trim()?.takeIf { it.isNotBlank() } ?: return fallback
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

    /** One label segment with format words stripped from both ends. */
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
        val tokens = text.split(Regex("\\s+"))
            .filter { it.isNotBlank() }
            .toMutableList()
        while (tokens.isNotEmpty() && isFormatWord(tokens.first())) {
            tokens.removeAt(0)
        }
        while (tokens.isNotEmpty() && isFormatWord(tokens.last())) {
            tokens.removeAt(tokens.lastIndex)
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
