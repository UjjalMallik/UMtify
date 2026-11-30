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
            fun long(k: String) = (o[k] as? JsonPrimitive)?.let { p -> p.longOrNull ?: p.contentOrNull?.toDoubleOrNull()?.toLong() }
            val mime = (o["mimeType"] as? JsonPrimitive)?.contentOrNull
            val duration = (o["durationMs"] as? JsonPrimitive)?.longOrNull
            val source = (o["source"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.replace(Regex("\\s+"), " ")?.trim()
                ?.take(MAX_SOURCE)?.ifBlank { null }
            val base = AudioStream(
                "", headersOf(o["headers"]), mime, duration, source = source,
                expiresInMs = long("expiresInMs")?.coerceAtLeast(0),
                bitDepth = long("bitDepth")?.toInt()?.takeIf { it in 8..32 },
                sampleRate = long("sampleRate")?.toInt()?.takeIf { it in 8_000..768_000 },
                codec = (o["codec"] as? JsonPrimitive)?.contentOrNull?.lowercase()?.takeIf { it.matches(Regex("[a-z0-9.+-]{1,16}")) },
            )
            val manifest = (o["manifest"] as? JsonPrimitive)?.contentOrNull
            if (manifest != null) {
                if (manifest.length > MAX_MANIFEST) throw ExtensionException("audio-source: manifest over 1 MB")
                val mpd = runCatching { String(java.util.Base64.getMimeDecoder().decode(manifest)) }.getOrNull()
                if (mpd == null || !mpd.contains("<MPD")) throw ExtensionException("audio-source: manifest is not a base64 MPEG-DASH manifest")
                Regex("(?:initialization|media)=\"([^\"]+)\"").findAll(mpd).forEach { checkUrl("audio-source", it.groupValues[1].replace("&amp;", "&")) }
                return base.copy(manifest = manifest)
            }
            val url = (o["url"] as? JsonPrimitive)?.contentOrNull ?: return null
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
    }?.filter { (k, v) -> k.lowercase() !in MEDIA_FORBIDDEN_HEADERS && k.length <= 64 && v.length <= 2_000 && k.none { it.isISOControl() || it == ':' } && v.none { it == '\r' || it == '\n' } }.orEmpty()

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
) {
    val lossless get() = format == "flac" || format == "dash-flac"

    companion object {
        val FORMATS = setOf("flac", "dash-flac", "m4a", "mp3")
        const val MAX_FILES = 10
        private const val MAX_MANIFEST = 1024 * 1024

        fun parseList(json: String): List<DownloadFile> {
            val root = runCatching { ExtJson.parseToJsonElement(json) }.getOrNull() ?: throw ExtensionException("download-source: not JSON")
            val items = when (root) {
                is JsonArray -> root
                is JsonObject -> (root["files"] as? JsonArray) ?: JsonArray(listOf(root))
                else -> throw ExtensionException("download-source: a list of files")
            }
            if (items.size > MAX_FILES) throw ExtensionException("download-source: more than $MAX_FILES files")
            return items.mapNotNull { e ->
                val o = e as? JsonObject ?: throw ExtensionException("download-source: each file is an object { url, format }")
                parse(o)
            }
        }

        private fun parse(o: JsonObject): DownloadFile? {
            refuseTransform(o)
            fun str(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull
            fun int(k: String) = (o[k] as? JsonPrimitive)?.longOrNull
            val format = str("format")?.lowercase() ?: throw ExtensionException("download-source: \"format\" (${FORMATS.joinToString()})")
            if (format !in FORMATS) throw ExtensionException("download-source: format \"$format\" unknown (${FORMATS.joinToString()})")
            val url = str("url")?.takeIf { it.isNotBlank() }
            val manifest = str("manifest")?.takeIf { it.isNotBlank() }
            if (format == "dash-flac") {
                if (manifest == null) throw ExtensionException("download-source: dash-flac needs \"manifest\" (base64)")
                if (manifest.length > MAX_MANIFEST) throw ExtensionException("download-source: manifest over 1 MB")
            } else {
                url ?: return null
                checkUrl("download-source", url)
            }
            return DownloadFile(
                url = if (format == "dash-flac") null else url,
                manifest = if (format == "dash-flac") manifest else null,
                headers = headersOf(o["headers"]),
                format = format,
                bitDepth = int("bitDepth")?.toInt()?.takeIf { it in 8..32 },
                sampleRate = int("sampleRate")?.toInt()?.takeIf { it in 8_000..768_000 },
                sizeHint = int("sizeHint")?.takeIf { it > 0 },
                provider = str("provider")?.take(40)?.ifBlank { null },
                isrcMatched = (o["isrcMatched"] as? JsonPrimitive)?.booleanOrNull ?: false,
            )
        }
    }
}
