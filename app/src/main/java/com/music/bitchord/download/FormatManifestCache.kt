package com.music.bitchord.download

import com.music.bitchord.data.sources.SourceLabels
import java.util.Locale

/**
 * In-memory cache of resolved download-format manifests, so reopening the
 * single-song sheet (or pricing a batch that overlaps a track just priced)
 * renders instantly instead of re-running every provider fan-out.
 *
 * Entries live for [TTL_MS] — long enough to cover sheet reopen / batch
 * overlap, short enough that signed stream URLs are not handed out stale.
 * Empty/failed resolutions are never cached: a track that found nothing
 * must retry providers next time, not replay the failure.
 *
 * Pure logic, no Android: TTL, keying and eviction are unit-tested with an
 * injectable [clock].
 */
class FormatManifestCache(
    private val ttlMs: Long = TTL_MS,
    private val maxEntries: Int = MAX_ENTRIES,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private data class Entry(
        val formats: List<DownloadFormatOption>,
        val storedAtMs: Long,
    )

    // Access-ordered so the eldest entry is the least recently used.
    private val entries = LinkedHashMap<String, Entry>(16, 0.75f, true)

    /** Cached formats for [key], or null when absent/expired. */
    @Synchronized
    fun get(key: String): List<DownloadFormatOption>? {
        val entry = entries[key] ?: return null
        if (clock() - entry.storedAtMs >= ttlMs) {
            entries.remove(key)
            return null
        }
        val now = clock()
        val live = entry.formats.filter {
            it.expiresAtMs == null || it.expiresAtMs > now + 30_000L
        }
        if (live.none { it.isLossless } &&
            entry.formats.any { it.isLossless }
        ) {
            entries.remove(key)
            return null
        }
        return live
    }

    /** Stores a completed manifest. Empty results are ignored. */
    @Synchronized
    fun put(key: String, formats: List<DownloadFormatOption>) {
        if (formats.isEmpty()) return
        entries[key] = Entry(formats, clock())
        while (entries.size > maxEntries) {
            val eldest = entries.keys.firstOrNull() ?: break
            entries.remove(eldest)
        }
    }

    @Synchronized
    fun invalidate(key: String) {
        entries.remove(key)
    }

    @Synchronized
    fun invalidateContaining(url: String) {
        entries.entries.removeIf { entry ->
            entry.value.formats.any { it.streamUrl == url }
        }
    }

    @Synchronized
    fun clear() {
        entries.clear()
    }

    @Synchronized
    fun size(): Int = entries.size

    companion object {
        /** 12 minutes: inside the 10–15 min window signed URLs stay valid. */
        const val TTL_MS: Long = 12 * 60 * 1000L
        const val MAX_ENTRIES: Int = 64

        /**
         * Cache identity for one track's manifest: the track itself
         * (videoId + normalized title/artist, so a re-titled row for the
         * same recording still hits while a different recording sharing an
         * id-less row does not collide), the Atmos preference (it changes
         * which streams providers return), and a fingerprint of the
         * enabled download providers (toggling a provider must not replay
         * a manifest resolved without it).
         */
        fun key(
            videoId: String,
            title: String,
            artist: String,
            allowAtmos: Boolean,
            providerFingerprint: String = "",
        ): String = listOf(
            videoId.trim(),
            normalize(title),
            normalize(artist),
            if (allowAtmos) "atmos" else "noatmos",
            providerFingerprint,
        ).joinToString("|")

        /** Lowercase, punctuation-insensitive form; keeps non-Latin scripts. */
        fun normalize(value: String): String =
            value.lowercase(Locale.ROOT)
                .replace(Regex("""[^\p{L}\p{M}\p{N}]+"""), " ")
                .trim()
    }
}

/**
 * Size/bitrate maths for emitting a format option *before* any network
 * probe: exact bytes when the URL itself carries them (googlevideo
 * `clen`), otherwise a duration × bitrate estimate flagged with `~`.
 * Probing is reserved for lossless options whose real size is unknown —
 * lossy options already know their kbps, so a HEAD round-trip per option
 * only ever delayed the sheet.
 *
 * Pure logic, no Android.
 */
object FormatSizeEstimator {

    data class InitialSize(
        val bytes: Long,
        val isEstimated: Boolean,
        val kbps: Int,
    )

    /**
     * googlevideo stream URLs carry the exact content length as the
     * `clen` query parameter; reading it is free and exact, unlike a
     * HEAD probe. Returns null when absent or not a positive number.
     */
    fun parseClen(url: String): Long? {
        val query = url.substringAfter('?', missingDelimiterValue = "")
            .substringBefore('#')
        if (query.isEmpty()) return null
        for (param in query.split('&')) {
            val eq = param.indexOf('=')
            if (eq <= 0) continue
            if (param.substring(0, eq) == "clen") {
                return param.substring(eq + 1).toLongOrNull()?.takeIf { it > 0L }
            }
        }
        return null
    }

    /** Declared kbps, or the canonical lossless rate for the bit depth. */
    fun effectiveKbps(isLossless: Boolean, bitDepth: Int?, declaredKbps: Int): Int = when {
        declaredKbps > 0 -> declaredKbps
        isLossless -> if ((bitDepth ?: 16) > 16) 2304 else 1411
        else -> declaredKbps
    }

    fun estimatedBytes(bitrateKbps: Int, durationSec: Int): Long {
        val kbps = bitrateKbps.coerceAtLeast(64).toLong()
        return (kbps * 1000L / 8L) * durationSec.coerceAtLeast(30)
    }

    /**
     * Size to emit immediately, without probing: `clen` when the URL
     * carries it (exact), else duration × effective bitrate (estimated).
     */
    fun initialSize(
        isLossless: Boolean,
        bitDepth: Int?,
        declaredKbps: Int,
        durationSec: Int,
        streamUrl: String,
    ): InitialSize {
        val kbps = effectiveKbps(isLossless, bitDepth, declaredKbps)
        val clen = parseClen(streamUrl)
        return if (clen != null) {
            InitialSize(bytes = clen, isEstimated = false, kbps = kbps)
        } else {
            InitialSize(
                bytes = estimatedBytes(kbps, durationSec),
                isEstimated = true,
                kbps = kbps,
            )
        }
    }

    /**
     * Whether an option still needs an asynchronous size probe after it
     * has been emitted. Only lossless options (whose real kbps varies
     * with the recording and whose label needs the mislabel guard) and
     * options with no known bitrate qualify; a lossy option with known
     * kbps is never probed. URLs that already carry `clen`, local files
     * and inline manifests have nothing to probe.
     */
    fun needsProbe(isLossless: Boolean, declaredKbps: Int, streamUrl: String): Boolean {
        if (!isLossless && declaredKbps > 0) return false
        if (!streamUrl.startsWith("https://") && !streamUrl.startsWith("http://")) return false
        return parseClen(streamUrl) == null
    }

    /** Average kbps implied by a probed content length. */
    fun kbpsFromBytes(bytes: Long, durationSec: Int): Int =
        if (durationSec > 0) {
            ((bytes * 8L) / (durationSec * 1000L)).toInt().coerceAtLeast(64)
        } else {
            0
        }

    /**
     * Guard against mislabeling a lossy fallback stream (~146–164 kbps)
     * as FLAC lossless. Codec-aware: bitrate alone never overrules a
     * stated lossless codec — a quiet/sparse genuine FLAC compresses
     * under 450 kbps and must not be dropped for it. The size guard
     * only fires when no lossless codec was stated ([codec] null or
     * not a lossless codec/mime), i.e. the lossless claim rests on
     * the label alone and the probed size contradicts it.
     */
    fun isMislabeledLossless(
        isLossless: Boolean,
        probedBytes: Long?,
        durationSec: Int,
        codec: String? = null,
    ): Boolean {
        if (!isLossless || probedBytes == null) return false
        if (SourceLabels.isLosslessCodecOrMime(codec)) return false
        return kbpsFromBytes(probedBytes, durationSec) in 1..449
    }

    fun formatSize(bytes: Long, isEstimated: Boolean): String {
        val prefix = if (isEstimated) "~" else ""
        val mb = bytes / (1024.0 * 1024.0)
        return if (mb >= 1.0) {
            String.format(Locale.US, "%s%.1f MB", prefix, mb)
        } else {
            val kb = bytes / 1024.0
            String.format(Locale.US, "%s%.0f KB", prefix, kb)
        }
    }
}
