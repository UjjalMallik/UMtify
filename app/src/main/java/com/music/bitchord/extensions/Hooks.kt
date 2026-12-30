/*
 * Ported from Orpheon (https://github.com/kota-zo/Orpheon),
 * base/extensions/src/main/kotlin/app/myspoti/extensions/Hooks.kt, GPL-3.0.
 */
package com.music.bitchord.extensions

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

@Serializable
data class TrackInfo(
    val id: String,
    val uri: String,
    val title: String,
    val artist: String,
    val artists: List<String>,
    val album: String,
    val durationMs: Long,
    val isrc: String? = null,
    val cover: String? = null,
    /** User Track length tolerance, seconds. */
    val matchToleranceSec: Int = 8,
    val isVideo: Boolean = false,
) {
    fun toJson(): String = ExtJson.encodeToString(serializer(), this)
}

/**
 * The named reason a hook answer is a clean empty, when it states
 * one: `notFoundReason` (or its snake_case / `reason` / `detail`
 * spellings) beside an `outcome` of not-found, or on its own with
 * no usable answer. A plain `none` in diagnostics hid four
 * different realities — catalogue absence, validation rejecting
 * every hit, a proxy error, a script that simply returned empty —
 * so any extension may name which one happened and the host
 * renders `none (<reason>)`. Sanitized like every other
 * extension-stated diagnostic text: one line, bounded, and with
 * the delimiters the diagnostic renderer parses on removed.
 */
internal fun hookNotFoundReason(
    o: JsonObject,
    explicitOnly: Boolean = false,
): String? =
    (if (explicitOnly) {
        listOf("notFoundReason", "not_found_reason")
    } else {
        listOf("notFoundReason", "not_found_reason", "reason", "detail")
    })
        .firstNotNullOfOrNull { key ->
            (o[key] as? JsonPrimitive)?.takeIf { it.isString }
                ?.content?.replace(Regex("\\s+"), " ")?.trim()
                ?.replace(";", ",")?.replace("(", "")?.replace(")", "")
                ?.take(120)?.trim()?.ifBlank { null }
        }

/**
 * An extension's lyrics, checked: at most [MAX_LINES] lines, times in milliseconds. A line may add
 * a [Line.translation] (in [translationLanguage]), a [Line.romanization], who sings it
 * ([Line.voice]) and backing vocals ([Line.background]); a wrong type for one of them is ignored,
 * never an error.
 */
data class LyricsResult(val provider: String, val synced: Boolean, val lines: List<Line>, val translationLanguage: String? = null) {
    data class Line(
        val startMs: Long, val endMs: Long?, val text: String, val words: List<Word>?,
        val translation: String? = null, val romanization: String? = null, val voice: Int? = null, val background: String? = null,
    )
    data class Word(val startMs: Long, val endMs: Long?, val text: String)

    val wordSynced: Boolean get() = synced && lines.any { !it.words.isNullOrEmpty() }

    companion object {
        const val MAX_LINES = 3_000

        /**
         * `{ provider?, synced?, translationLanguage?, lines: [{ time?, end?, text, words?: [{ time, end?, text }],
         * translation?, romanization?, voice?, background? }] }`, or `{ provider?, plain: "text" }`.
         * Null when there is nothing to show.
         */
        fun parse(json: String, fallbackProvider: String): LyricsResult? {
            val o = runCatching { ExtJson.parseToJsonElement(json).jsonObject }.getOrNull() ?: throw ExtensionException("lyrics: not an object")
            val provider = (o["provider"] as? JsonPrimitive)?.contentOrNull?.take(40)?.ifBlank { null } ?: fallbackProvider
            val plain = (o["plain"] as? JsonPrimitive)?.contentOrNull
            if (o["lines"] == null && plain != null) {
                val lines = plain.lines().take(MAX_LINES).map { Line(0, null, it.take(500), null) }
                return LyricsResult(provider, false, lines).takeIf { lines.any { it.text.isNotBlank() } }
            }
            val raw = (o["lines"] as? JsonArray) ?: throw ExtensionException("lyrics: \"lines\" (an array) or \"plain\" (a text)")
            if (raw.size > MAX_LINES) throw ExtensionException("lyrics: more than $MAX_LINES lines")
            val lines = raw.map { e ->
                val l = e as? JsonObject ?: throw ExtensionException("lyrics: each line is an object { time, text }")
                val words = (l["words"] as? JsonArray)?.take(200)?.map { w ->
                    val wo = w.jsonObject
                    Word(ms(wo["time"]) ?: throw ExtensionException("lyrics: a word without its time"), ms(wo["end"]), text(wo["text"]))
                }
                Line(
                    ms(l["time"]) ?: 0, ms(l["end"]), text(l["text"]), words?.takeIf { it.isNotEmpty() },
                    translation = optText(l["translation"]), romanization = optText(l["romanization"]),
                    voice = voice(l["voice"]), background = optText(l["background"]),
                )
            }
            val synced = (o["synced"] as? JsonPrimitive)?.booleanOrNull ?: raw.any { (it as JsonObject)["time"] != null }
            val language = (o["translationLanguage"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { LANGUAGE.matches(it) }
            return LyricsResult(provider, synced, lines, language).takeIf { lines.any { it.text.isNotBlank() } }
        }

        private val LANGUAGE = Regex("[A-Za-z]{2,3}([-_][A-Za-z0-9]{2,8}){0,2}")

        /** An optional text: a string, trimmed, 500 characters at most; anything else is none. */
        private fun optText(e: kotlinx.serialization.json.JsonElement?): String? =
            (e as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.take(500)?.ifBlank { null }

        /** Who sings: 1, 2... (0: together) as a number, "2" or "v2"; anything else is unknown. */
        private fun voice(e: kotlinx.serialization.json.JsonElement?): Int? {
            val p = e as? JsonPrimitive ?: return null
            val n = p.longOrNull ?: p.contentOrNull?.trim()?.removePrefix("v")?.toLongOrNull() ?: return null
            return n.takeIf { it in 0..99 }?.toInt()
        }

        private fun ms(e: kotlinx.serialization.json.JsonElement?): Long? =
            (e as? JsonPrimitive)?.let { p -> p.longOrNull ?: p.contentOrNull?.toDoubleOrNull()?.toLong() }?.coerceAtLeast(0)

        private fun text(e: kotlinx.serialization.json.JsonElement?): String = (e as? JsonPrimitive)?.contentOrNull?.take(500).orEmpty()
    }
}

data class AudioStream(
    val url: String,
    val headers: Map<String, String>,
    val mimeType: String?,
    val durationMs: Long?,
    val providerId: String? = null,
    val manifest: String? = null,
    val expiresInMs: Long? = null,
    val bitDepth: Int? = null,
    val sampleRate: Int? = null,
    val codec: String? = null,
    val source: String? = null,
    /** Stated encoded bitrate, when the extension reports one. */
    val bitrateKbps: Int? = null,
    /** Stated file size, when the extension reports one. */
    val sizeBytes: Long? = null,
    /** Claimed recording identity, when the extension states it. */
    val title: String? = null,
    val artist: String? = null,
    val isrc: String? = null,
    val isrcMatched: Boolean = false,
) {
    fun keepMs(maxMs: Long): Long = expiresInMs?.coerceIn(0, maxMs) ?: maxMs

    fun qualityLabel(): String? = listOfNotNull(
        codec?.uppercase(),
        bitDepth?.let { "$it-bit" },
        sampleRate?.let { hz -> (if (hz % 1000 == 0) "${hz / 1000}" else "%.1f".format(java.util.Locale.ROOT, hz / 1000.0)) + " kHz" },
    ).takeIf { it.isNotEmpty() }?.joinToString(" · ") ?: source

    companion object {
        private const val MAX_MANIFEST = 1024 * 1024
        private const val MAX_SOURCE = 80

        fun parse(json: String): AudioStream? {
            val o = runCatching { ExtJson.parseToJsonElement(json).jsonObject }.getOrNull() ?: throw ExtensionException("audio-source: not an object")
            refuseTransform(o)
            // Field-name variants are the commonest silent drop: an
            // extension answering sampleRateHz / bit_depth / kbps /
            // provider was parsed as if it had said nothing, and its
            // FLAC then failed tier/dedupe checks downstream.
            fun long(vararg keys: String): Long? = keys.firstNotNullOfOrNull { k ->
                (o[k] as? JsonPrimitive)?.let { p ->
                    p.longOrNull ?: p.contentOrNull?.toDoubleOrNull()?.toLong()
                }
            }
            fun str(vararg keys: String): String? = keys.firstNotNullOfOrNull { k ->
                (o[k] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
            }
            val mime = str("mimeType", "mime", "contentType", "mediaType")
            // Range-checked like every other stated number: a zero,
            // negative, or seconds-in-the-ms-field duration is missing
            // evidence, not a stated runtime, and must not block the
            // seconds fallback.
            val duration = long("durationMs", "duration_ms")
                ?.takeIf { it in 1_000L..7_200_000L }
                ?: long("durationSec", "durationSeconds", "lengthSec", "duration")?.takeIf { it in 1..7_200 }?.times(1_000L)
            val identity = identityOf(o)
            val source = str("source", "provider", "providerName", "sourceName")
                ?.replace(Regex("\\s+"), " ")?.trim()
                ?.take(MAX_SOURCE)?.ifBlank { null }
            // A bare hiRes:true is a tier claim, not a stated bit
            // depth: it never synthesizes 24-bit (Hi-Res selection
            // needs a stated depth over 16); depth stays as stated
            // or unknown.
            val base = AudioStream(
                "", headersOf(o["headers"]), mime, duration, source = source,
                expiresInMs = long("expiresInMs")?.coerceAtLeast(0),
                bitDepth = long("bitDepth", "bit_depth", "bitsPerSample", "bits")
                    ?.toInt()?.takeIf { it in 8..32 },
                sampleRate = long("sampleRate", "sampleRateHz", "sample_rate", "samplingRate")
                    ?.toInt()?.let { if (it in 8..768) it * 1_000 else it }
                    ?.takeIf { it in 8_000..768_000 },
                codec = str("codec", "format", "container")?.lowercase()
                    ?.substringAfterLast('/')
                    ?.takeIf { it.matches(Regex("[a-z0-9.+-]{1,16}")) },
                bitrateKbps = long("bitrateKbps", "kbps", "bitrate")
                    ?.let { if (it > 10_000L) it / 1_000L else it }
                    ?.toInt()?.takeIf { it in 16..20_000 },
                sizeBytes = long("sizeBytes", "size", "fileSize", "contentLength")
                    ?.takeIf { it > 0L },
                title = identity.title,
                artist = identity.artist,
                isrc = identity.isrc,
                isrcMatched = (o["isrcMatched"] as? JsonPrimitive)
                    ?.booleanOrNull ?: false,
            )
            val manifest = (o["manifest"] as? JsonPrimitive)?.contentOrNull
            if (manifest != null) {
                if (manifest.length > MAX_MANIFEST) throw ExtensionException("audio-source: manifest over 1 MB")
                val mpd = DashManifest.decodeBase64(manifest)
                    ?: throw ExtensionException("audio-source: manifest is not a base64 MPEG-DASH manifest")
                DashManifest.validate("audio-source", mpd)
                return base.copy(manifest = DashManifest.stripDataWrapper(manifest))
            }
            val url = listOf("url", "streamUrl", "stream_url", "streamURL", "audioUrl")
                .firstNotNullOfOrNull { k ->
                    (o[k] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                } ?: return null
            checkUrl("audio-source", url)
            return base.copy(url = url)
        }
    }
}

object AudioQuery {
    /**
     * [quality] is the lossless tier ask (`hi-res` / `cd` /
     * `small`, same vocabulary as [DownloadQuery]): plain
     * Lossless must reach the script as `cd`, or a script whose
     * own default is HI_RES answers 24-bit on a 16-bit tier and
     * the host then filters its only answer out. The tier name
     * rides beside it for scripts that read that spelling.
     */
    fun toJson(
        track: TrackInfo,
        ahead: Boolean,
        quality: String = "hi-res",
    ): String {
        require(quality in DownloadQuery.QUALITIES) { "quality $quality" }
        val o = ExtJson.encodeToJsonElement(TrackInfo.serializer(), track).jsonObject
        return JsonObject(
            o + ("ahead" to JsonPrimitive(ahead)) +
                ("quality" to JsonPrimitive(quality)) +
                ("losslessQualityTier" to JsonPrimitive(
                    if (quality == "hi-res") "HI_RES_LOSSLESS" else "LOSSLESS",
                )),
        ).toString()
    }
}

/**
 * Claimed recording identity from a hook answer. Extensions state it
 * as title/artist/isrc fields or as one `matchedTrack` string in the
 * "Artist - Title" shape some scripts already return; both spellings
 * are read so the identity gate has evidence to judge. Absent stays
 * absent — never filled from the request.
 */
internal data class ClaimedIdentity(
    val title: String?,
    val artist: String?,
    val isrc: String?,
)

internal fun identityOf(o: JsonObject): ClaimedIdentity {
    // Identity may be top-level, nested under track/matched/
    // metadata, an artists array, or a performer object. Reading
    // only top-level string primitives made correct third-party
    // answers look identity-less to the gate.
    val scopes = listOfNotNull(
        o,
        o["track"] as? JsonObject,
        o["matched"] as? JsonObject,
        o["match"] as? JsonObject,
        o["metadata"] as? JsonObject,
    )
    fun nameOf(v: kotlinx.serialization.json.JsonElement?): String? = when (v) {
        is JsonPrimitive -> v.contentOrNull
        is JsonArray -> v.mapNotNull { nameOf(it) }
            .joinToString(", ").takeIf { it.isNotBlank() }
        is JsonObject -> nameOf(v["name"]) ?: nameOf(v["title"])
        else -> null
    }?.replace(Regex("\\s+"), " ")?.trim()?.take(300)
        ?.takeIf { it.isNotBlank() }
    fun str(vararg keys: String): String? =
        scopes.firstNotNullOfOrNull { scope ->
            keys.firstNotNullOfOrNull { k -> nameOf(scope[k]) }
        }
    var title = str("title", "trackTitle", "track_title", "name")
    var artist = str(
        "artist", "artists", "performer", "artistName", "artistNames",
    )
    if (title == null) {
        str("matchedTrack", "matched_track")?.let { matched ->
            val dash = matched.indexOf(" - ")
            if (dash > 0) {
                if (artist == null) artist = matched.substring(0, dash).trim()
                title = matched.substring(dash + 3)
                    .substringBefore(" [").trim()
                    .takeIf { it.isNotBlank() }
            } else {
                title = matched
            }
        }
    }
    return ClaimedIdentity(
        title = title,
        artist = artist,
        isrc = str("isrc", "ISRC"),
    )
}

private fun refuseTransform(o: JsonObject) {
    if (o["transform"] != null) throw ExtensionException("transform: the app does not decrypt media")
}

/**
 * An extension-returned media URL, checked strictly: http(s) only,
 * parseable by the same parser the fetch will use (OkHttp — an
 * encoded/IDN/IPv6 host is judged in its canonical form, not the
 * spelling the extension chose), no embedded credentials (headers
 * are the mechanism for those), and no private/loopback/link-local/
 * metadata literal host. DNS resolution and redirect targets are
 * guarded again at fetch time by [SafeNet.guardedClient]; this is
 * the early, diagnostic-carrying refusal.
 */
internal fun checkUrl(hook: String, url: String) {
    val parsed = url.trim().toHttpUrlOrNull()
        ?: throw ExtensionException("$hook: not an http(s) URL")
    if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) {
        throw ExtensionException("$hook: the url must not embed credentials")
    }
    if (SafeNet.isPrivateHost(parsed.host)) {
        throw ExtensionException("$hook: ${parsed.host} is a local address")
    }
}

private val MEDIA_FORBIDDEN_HEADERS = setOf("host", "content-length", "connection", "cookie", "set-cookie", "transfer-encoding", "proxy-authorization", "upgrade", "x-forwarded-for")

internal fun headersOf(e: kotlinx.serialization.json.JsonElement?): Map<String, String> =
    (e as? JsonObject)?.entries?.take(20)?.associate { (k, v) ->
        k to ((v as? JsonPrimitive)?.contentOrNull ?: v.toString())
    }?.filter { (k, v) ->
        // RFC 7230 token names only, and no control chars in values (tab
        // excepted): anything else makes OkHttp throw when applied.
        k.lowercase() !in MEDIA_FORBIDDEN_HEADERS && k.length <= 64 && v.length <= 2_000 &&
            k.isNotEmpty() && k.all {
                it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' ||
                    it in "!#$%&'*+-.^_`|~"
            } &&
            v.none { it.isISOControl() && it != '\t' }
    }.orEmpty()

object DownloadQuery {
    val QUALITIES = listOf("hi-res", "cd", "small")

    fun toJson(track: TrackInfo, quality: String): String {
        require(quality in QUALITIES) { "quality $quality" }
        val o = ExtJson.encodeToJsonElement(TrackInfo.serializer(), track).jsonObject
        return JsonObject(
            o + ("quality" to JsonPrimitive(quality)) +
                ("losslessQualityTier" to JsonPrimitive(
                    if (quality == "hi-res") "HI_RES_LOSSLESS" else "LOSSLESS",
                )),
        ).toString()
    }
}

data class DownloadFile(
    val url: String?,
    val manifest: String?,
    val headers: Map<String, String>,
    val format: String,
    val bitDepth: Int?,
    val sampleRate: Int?,
    val sizeHint: Long?,
    val provider: String?,
    val isrcMatched: Boolean,
    /** Stated encoded bitrate, when the extension reports one. */
    val bitrateKbps: Int? = null,
    /** Claimed recording identity, when the extension states it. */
    val title: String? = null,
    val artist: String? = null,
    val isrc: String? = null,
    val durationMs: Long? = null,
) {
    val lossless get() = format in setOf("flac", "dash-flac", "alac", "wav", "lossless")

    companion object {
        val FORMATS = setOf(
            "flac", "dash-flac", "alac", "wav", "lossless",
            "m4a", "mp3", "opus", "aac",
        )

        /**
         * A download file's format as extensions actually spell it —
         * `FLAC`, `audio/flac`, `flac-24` — folded to the canonical
         * set. The exact-match check this replaces threw on the
         * first variant spelling, discarding the whole list: one
         * `FLAC` row made an enabled extension vanish from the
         * picker entirely.
         *
         * Codec truth: `lossless` / `hi-res` name a tier, not a
         * codec, so they fold to `lossless` (claimed lossless,
         * codec unstated) — never to `flac`, which would stamp an
         * ALAC/WAV/unknown file as FLAC in the picker, the pill
         * and the saved file's extension. A bare `dash` likewise
         * says nothing about the codec inside, so only an explicit
         * `dash-flac` spelling is the DASH-FLAC format.
         */
        fun normalizeFormat(raw: String?): String? {
            val value = raw?.trim()?.lowercase()?.substringAfterLast('/')
                ?.replace('_', '-')?.takeIf { it.isNotBlank() } ?: return null
            return when {
                value in FORMATS -> value
                value == "flac-dash" || value.startsWith("dash-flac") -> "dash-flac"
                value == "lossless" || value.startsWith("hi-res") ||
                    value.startsWith("hires") -> "lossless"
                value.startsWith("flac") -> "flac"
                value.startsWith("alac") -> "alac"
                value.startsWith("wav") || value == "wave" -> "wav"
                value.startsWith("mp4a") || value.startsWith("aac") -> "aac"
                value.startsWith("m4a") -> "m4a"
                value.startsWith("mp3") || value.startsWith("mpeg") -> "mp3"
                value.startsWith("opus") || value.startsWith("ogg") -> "opus"
                else -> null
            }
        }
        /**
         * Format an explicit URL path extension names, or null.
         * Query/fragment/matrix params are stripped first, so
         * `track.flac#t=0` counts and `/download?file=x.flac`
         * does not.
         */
        internal fun formatFromUrlExtension(url: String): String? {
            val path = url.substringBefore('?').substringBefore('#')
                .substringBefore(';').trimEnd('/').lowercase()
            return when {
                path.endsWith(".flac") -> "flac"
                path.endsWith(".alac") -> "alac"
                path.endsWith(".wav") || path.endsWith(".aiff") -> "wav"
                path.endsWith(".m4a") -> "m4a"
                path.endsWith(".mp3") -> "mp3"
                path.endsWith(".opus") -> "opus"
                path.endsWith(".aac") -> "aac"
                else -> null
            }
        }

        const val MAX_FILES = 10
        private const val MAX_MANIFEST = 1024 * 1024

        fun parseList(json: String): List<DownloadFile> {
            val root = runCatching { ExtJson.parseToJsonElement(json) }.getOrNull() ?: throw ExtensionException("download-source: not JSON")
            val items = when (root) {
                is JsonArray -> root
                is JsonObject -> (root["files"] as? JsonArray) ?: JsonArray(listOf(root))
                else -> throw ExtensionException("download-source: a list of files")
            }
            // One malformed file must not discard its siblings: each
            // entry parses on its own, and an over-long list is
            // trimmed rather than refused wholesale.
            return items.take(MAX_FILES).mapNotNull { e ->
                val o = e as? JsonObject ?: return@mapNotNull null
                runCatching { parse(o) }.getOrNull()
            }
        }

        private fun parse(o: JsonObject): DownloadFile? {
            refuseTransform(o)
            fun str(vararg keys: String): String? = keys.firstNotNullOfOrNull { k ->
                (o[k] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
            }
            fun int(vararg keys: String): Long? = keys.firstNotNullOfOrNull { k ->
                (o[k] as? JsonPrimitive)?.let { p ->
                    p.longOrNull ?: p.contentOrNull?.toDoubleOrNull()?.toLong()
                }
            }
            val url = str("url", "streamUrl", "stream_url", "streamURL", "downloadUrl")
            // A stated format wins; a missing/unknown one falls
            // back to an explicit file extension in the URL path
            // (a bare .flac URL is a FLAC file, not a drop). A
            // filename hiding in the query is not a signal.
            val format = normalizeFormat(str("format", "codec", "container", "mimeType"))
                ?: url?.let { formatFromUrlExtension(it) }
                ?: return null
            val manifest = str("manifest")
            if (format == "dash-flac") {
                if (manifest == null) throw ExtensionException("download-source: dash-flac needs \"manifest\" (base64)")
                if (manifest.length > MAX_MANIFEST) throw ExtensionException("download-source: manifest over 1 MB")
                // The manifest is base64 MPD text, never a URL or a
                // data: URI passed verbatim to the player/downloader:
                // "http://169.254.169.254/..." as a manifest used to
                // become a fetchable picker row. A data: base64
                // wrapper is unwrapped and validated the same way.
                val mpd = DashManifest.decodeBase64(manifest)
                    ?: throw ExtensionException(
                        "download-source: manifest is not a base64 MPEG-DASH manifest",
                    )
                DashManifest.validate("download-source", mpd)
            } else {
                url ?: return null
                checkUrl("download-source", url)
            }
            // Bare hiRes:true never synthesizes 24-bit — see the
            // audio hook. Stated depth or unknown.
            return DownloadFile(
                url = if (format == "dash-flac") null else url,
                manifest = if (format == "dash-flac") {
                    DashManifest.stripDataWrapper(manifest!!)
                } else {
                    null
                },
                headers = headersOf(o["headers"]),
                format = format,
                bitDepth = int("bitDepth", "bit_depth", "bitsPerSample", "bits")
                    ?.toInt()?.takeIf { it in 8..32 },
                sampleRate = int("sampleRate", "sampleRateHz", "sample_rate", "samplingRate")
                    ?.toInt()?.let { if (it in 8..768) it * 1_000 else it }
                    ?.takeIf { it in 8_000..768_000 },
                sizeHint = int("sizeHint", "sizeBytes", "size", "fileSize", "contentLength")
                    ?.takeIf { it > 0 },
                provider = str("provider", "source", "providerName", "sourceName")
                    ?.replace(Regex("\\s+"), " ")?.trim()?.take(80)?.ifBlank { null },
                isrcMatched = (o["isrcMatched"] as? JsonPrimitive)?.booleanOrNull ?: false,
                bitrateKbps = int("bitrateKbps", "kbps", "bitrate")
                    ?.let { if (it > 10_000L) it / 1_000L else it }
                    ?.toInt()?.takeIf { it in 16..20_000 },
                title = identityOf(o).title,
                artist = identityOf(o).artist,
                isrc = identityOf(o).isrc,
                durationMs = int("durationMs", "duration_ms")
                    ?.takeIf { it in 1_000L..7_200_000L }
                    ?: int("durationSec", "durationSeconds", "lengthSec", "duration")
                        ?.takeIf { it in 1..7_200 }?.times(1_000L),
            )
        }
    }
}

/**
 * Extension-supplied MPEG-DASH manifests: decoding and the URL
 * surface inside them. A manifest is an index of fetchable URLs —
 * `<BaseURL>` elements, `initialization`/`media` segment templates,
 * `SegmentURL` entries, a `<Location>` update URL — and every one
 * of them reaches the player/downloader, so every one is checked
 * like a returned media URL. Relative references resolve against
 * the `<BaseURL>` chain (the only base a `data:` manifest has);
 * a relative reference with no base is refused rather than handed
 * to a fetcher that would guess.
 */
internal object DashManifest {

    private const val DATA_PREFIX = "data:application/dash+xml;base64,"

    /** The base64 payload with any `data:` wrapper removed. */
    fun stripDataWrapper(manifest: String): String =
        manifest.trim().removePrefix(DATA_PREFIX).trim()

    /** Decoded MPD text, or null when [manifest] is not base64 MPD. */
    fun decodeBase64(manifest: String): String? {
        val payload = stripDataWrapper(manifest)
        // A URL or raw XML is not the contract; refusing here is
        // what stops a manifest field becoming a fetchable row.
        if (payload.startsWith("http", ignoreCase = true) || payload.contains('<')) {
            return null
        }
        return runCatching {
            String(java.util.Base64.getMimeDecoder().decode(payload))
        }.getOrNull()?.takeIf { it.contains("<MPD") }
    }

    private fun unescape(value: String): String = value
        .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
        .replace("&quot;", "\"").replace("&apos;", "'")

    /** `<BaseURL>` texts in document order, unescaped. */
    fun baseUrls(mpd: String): List<String> =
        Regex("""<BaseURL[^>]*>([^<]+)</BaseURL>""", RegexOption.IGNORE_CASE)
            .findAll(mpd).map { unescape(it.groupValues[1].trim()) }.toList()

    /**
     * The effective base relative references resolve against: the
     * `<BaseURL>` chain folded in order, or null when the manifest
     * declares none (or one that is not an absolute http(s) URL).
     */
    fun effectiveBase(mpd: String): okhttp3.HttpUrl? {
        var base: okhttp3.HttpUrl? = null
        for (raw in baseUrls(mpd)) {
            base = if (base == null) {
                raw.toHttpUrlOrNull()
            } else {
                base.resolve(raw)
            } ?: return null
        }
        return base
    }

    /** Segment-template placeholders filled with a sample value. */
    private fun sampleTemplate(template: String): String =
        Regex("""\$[A-Za-z]+(?:%[^$]*)?\$""").replace(template, "1")
            .replace("$$", "$")

    /**
     * Every fetchable reference in [mpd], resolved to absolute
     * http(s) URLs: BaseURL chain, initialization/media templates,
     * SegmentURL media/index, Location. Throws [ExtensionException]
     * on a reference that cannot be resolved or is not http(s).
     */
    fun resolvedReferences(hook: String, mpd: String): List<String> {
        val base = effectiveBase(mpd)
        val refs = mutableListOf<String>()
        fun add(rawValue: String, template: Boolean = false) {
            val raw = unescape(rawValue.trim())
            if (raw.isEmpty()) return
            val sampled = if (template) sampleTemplate(raw) else raw
            val absolute = sampled.toHttpUrlOrNull()
                ?: base?.resolve(sampled)
                ?: throw ExtensionException(
                    "$hook: manifest reference \"$raw\" is not an absolute http(s) URL " +
                        "and the manifest declares no usable BaseURL",
                )
            refs += absolute.toString()
        }
        baseUrls(mpd).forEach { add(it) }
        Regex("""\b(?:initialization|media|sourceURL|index)\s*=\s*"([^"]+)"""")
            .findAll(mpd).forEach { add(it.groupValues[1], template = true) }
        Regex("""<Location[^>]*>([^<]+)</Location>""", RegexOption.IGNORE_CASE)
            .findAll(mpd).forEach { add(it.groupValues[1]) }
        return refs.distinct()
    }

    /** Refuses the manifest when any reference is private/malformed. */
    fun validate(hook: String, mpd: String) {
        resolvedReferences(hook, mpd).forEach { checkUrl(hook, it) }
    }

    /**
     * The initialization/media templates resolved against the
     * BaseURL chain, for fetchers that walk segments themselves.
     * Null when either template is missing or unresolvable.
     */
    fun segmentTemplates(mpd: String): Pair<String, String>? {
        val base = effectiveBase(mpd)
        fun template(name: String): String? {
            val raw = Regex("""\b$name\s*=\s*"([^"]+)"""")
                .find(mpd)?.groupValues?.get(1)?.let(::unescape) ?: return null
            if (raw.toHttpUrlOrNull() != null) return raw
            base?.resolve(sampleTemplate(raw)) ?: return null
            // Rebuild the template on the resolved origin/path: the
            // sampled placeholder became "1" in the last segment,
            // so resolve the raw template's directory instead and
            // re-attach its file part verbatim.
            val dir = raw.substringBeforeLast('/', "")
            val file = raw.substringAfterLast('/')
            val resolvedDir = if (dir.isEmpty()) {
                base.toString()
            } else {
                base.resolve("$dir/")?.toString() ?: return null
            }
            return resolvedDir.trimEnd('/') + "/" + file
        }
        val init = template("initialization") ?: return null
        val media = template("media") ?: return null
        return init to media
    }
}
