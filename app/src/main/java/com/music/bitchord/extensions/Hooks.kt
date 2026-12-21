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
) {
    fun toJson(): String = ExtJson.encodeToString(serializer(), this)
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
            fun flag(vararg keys: String): Boolean = keys.any { k ->
                (o[k] as? JsonPrimitive)?.booleanOrNull == true
            }
            val mime = str("mimeType", "mime", "contentType", "mediaType")
            val duration = long("durationMs", "duration_ms")
                ?: long("durationSec", "duration")?.takeIf { it in 1..7_200 }?.times(1_000L)
            val source = str("source", "provider", "providerName", "sourceName")
                ?.replace(Regex("\\s+"), " ")?.trim()
                ?.take(MAX_SOURCE)?.ifBlank { null }
            val hiRes = flag("hiRes", "hi_res", "isHiRes", "hires")
            val base = AudioStream(
                "", headersOf(o["headers"]), mime, duration, source = source,
                expiresInMs = long("expiresInMs")?.coerceAtLeast(0),
                bitDepth = long("bitDepth", "bit_depth", "bitsPerSample", "bits")
                    ?.toInt()?.takeIf { it in 8..32 }
                    ?: if (hiRes) 24 else null,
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
            )
            val manifest = (o["manifest"] as? JsonPrimitive)?.contentOrNull
            if (manifest != null) {
                if (manifest.length > MAX_MANIFEST) throw ExtensionException("audio-source: manifest over 1 MB")
                val mpd = runCatching { String(java.util.Base64.getMimeDecoder().decode(manifest)) }.getOrNull()
                if (mpd == null || !mpd.contains("<MPD")) throw ExtensionException("audio-source: manifest is not a base64 MPEG-DASH manifest")
                Regex("(?:initialization|media)=\"([^\"]+)\"").findAll(mpd).forEach { checkUrl("audio-source", it.groupValues[1].replace("&amp;", "&")) }
                return base.copy(manifest = manifest)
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
    fun toJson(track: TrackInfo, ahead: Boolean): String {
        val o = ExtJson.encodeToJsonElement(TrackInfo.serializer(), track).jsonObject
        return JsonObject(o + ("ahead" to JsonPrimitive(ahead))).toString()
    }
}

private fun refuseTransform(o: JsonObject) {
    if (o["transform"] != null) throw ExtensionException("transform: the app does not decrypt media")
}

internal fun checkUrl(hook: String, url: String) {
    val scheme = url.substringBefore(':').lowercase()
    if (scheme != "https" && scheme != "http") throw ExtensionException("$hook: the url must be http(s)")
    val host = runCatching { java.net.URI(url).host?.lowercase() }.getOrNull() ?: throw ExtensionException("$hook: not a URL")
    if (ExtensionRuntime.isPrivate(host)) throw ExtensionException("$hook: $host is a local address")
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
        return JsonObject(o + ("quality" to JsonPrimitive(quality))).toString()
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
) {
    val lossless get() = format in setOf("flac", "dash-flac", "alac", "wav")

    companion object {
        val FORMATS = setOf(
            "flac", "dash-flac", "alac", "wav", "m4a", "mp3", "opus", "aac",
        )

        /**
         * A download file's format as extensions actually spell it —
         * `FLAC`, `audio/flac`, `flac-24`, `lossless`, `dash` — folded
         * to the canonical set. The exact-match check this replaces
         * threw on the first variant spelling, discarding the whole
         * list: one `FLAC` row made an enabled extension vanish from
         * the picker entirely.
         */
        fun normalizeFormat(raw: String?): String? {
            val value = raw?.trim()?.lowercase()?.substringAfterLast('/')
                ?.replace('_', '-')?.takeIf { it.isNotBlank() } ?: return null
            return when {
                value in FORMATS -> value
                value.startsWith("dash") -> "dash-flac"
                value.startsWith("flac") || value == "lossless" ||
                    value.startsWith("hi-res") || value.startsWith("hires") -> "flac"
                value.startsWith("alac") -> "alac"
                value.startsWith("wav") || value == "wave" -> "wav"
                value.startsWith("mp4a") || value.startsWith("aac") -> "aac"
                value.startsWith("m4a") -> "m4a"
                value.startsWith("mp3") || value.startsWith("mpeg") -> "mp3"
                value.startsWith("opus") || value.startsWith("ogg") -> "opus"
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
            fun flag(vararg keys: String): Boolean = keys.any { k ->
                (o[k] as? JsonPrimitive)?.booleanOrNull == true
            }
            val format = normalizeFormat(str("format", "codec", "container", "mimeType"))
                ?: return null
            val url = str("url", "streamUrl", "stream_url", "streamURL", "downloadUrl")
            val manifest = str("manifest")
            if (format == "dash-flac") {
                if (manifest == null) throw ExtensionException("download-source: dash-flac needs \"manifest\" (base64)")
                if (manifest.length > MAX_MANIFEST) throw ExtensionException("download-source: manifest over 1 MB")
            } else {
                url ?: return null
                checkUrl("download-source", url)
            }
            val hiRes = flag("hiRes", "hi_res", "isHiRes", "hires")
            return DownloadFile(
                url = if (format == "dash-flac") null else url,
                manifest = if (format == "dash-flac") manifest else null,
                headers = headersOf(o["headers"]),
                format = format,
                bitDepth = int("bitDepth", "bit_depth", "bitsPerSample", "bits")
                    ?.toInt()?.takeIf { it in 8..32 }
                    ?: if (hiRes) 24 else null,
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
            )
        }
    }
}
