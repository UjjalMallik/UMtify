package com.music.bitchord.playback

import com.music.bitchord.data.NerdStats
import java.util.concurrent.ConcurrentHashMap

/**
 * Byte-level facts about streams actually being read, keyed by the
 * exact URL (or virtual playback URI) they were read from.
 *
 * This exists because the format picker knew a Qobuz FLAC was
 * 19.0 MB / 989 kbps while the Now Playing pill said "Bitrate
 * unknown": the picker probes `Content-Length` itself, but nothing
 * on the playback path ever looked at the response headers of the
 * stream the player was already reading — `Format.bitrate` is unset
 * for the FLAC extractor, the candidate's stated kbps was the PCM
 * rate (filtered as fabrication), and the media item's URI is a
 * virtual `bitchord://` one carrying no `clen`. The bytes, and
 * their headers, were there all along; nobody recorded them.
 *
 * Two observation points write here:
 *  - below the disk cache (the real HTTP open): response headers
 *    give the exact total via `Content-Range`/`Content-Length`;
 *  - above the cache (what the extractor is delivered, cache hits
 *    included): distinct byte intervals delivered, which is what
 *    the live bitrate slope is measured from when no total is known
 *    (chunked responses, DASH segments).
 *
 * Keying by exact URL is the cross-source-bleed guard: a size
 * recorded for one candidate's URL can only ever describe that
 * candidate. The picker also records its probed exact sizes here
 * under the row's stream URL, so a size it measured for the exact
 * stream that then plays is not thrown away.
 */
object StreamByteTelemetry {

    private class Entry {
        @Volatile var totalBytes: Long? = null
        /** Merged [start, end) intervals of distinct bytes delivered. */
        val intervals = mutableListOf<LongRange>()
        @Volatile var distinctBytes: Long = 0L
        @Volatile var lastSeenMs: Long = System.currentTimeMillis()
    }

    private val entries = ConcurrentHashMap<String, Entry>()

    private fun entryFor(key: String): Entry {
        if (entries.size >= MAX_ENTRIES && !entries.containsKey(key)) {
            // Evict the stalest; these are per-play facts, not a store.
            entries.entries.minByOrNull { it.value.lastSeenMs }
                ?.let { entries.remove(it.key) }
        }
        return entries.getOrPut(key) { Entry() }.also {
            it.lastSeenMs = System.currentTimeMillis()
        }
    }

    /**
     * Records one data-source open. [returnedLength] is what `open`
     * returned (remaining bytes, or -1 when unset); [requestedLength]
     * is the spec's bounded length, or null for open-ended.
     */
    fun recordOpen(
        key: String?,
        position: Long,
        returnedLength: Long,
        requestedLength: Long?,
        responseHeaders: Map<String, List<String>> = emptyMap(),
    ) {
        val k = key?.takeIf { it.isNotBlank() } ?: return
        val entry = entryFor(k)
        val total = NerdStats.totalBytesFromHttpHeaders(
            headers = responseHeaders,
            position = position,
            returnedLength = returnedLength,
            requestedLength = requestedLength,
        ) ?: clenOf(k)
            ?: if (requestedLength == null && returnedLength > 0L) {
                // Open-ended read whose length the source itself
                // states (cache metadata, local file): position +
                // remaining is the whole resource.
                position.coerceAtLeast(0L) + returnedLength
            } else {
                null
            }
        if (total != null && total > 0L) {
            // Totals for one URL only ever agree; keep the largest so
            // a chunk-sized misread can never shrink a known total.
            val known = entry.totalBytes
            if (known == null || total > known) entry.totalBytes = total
        }
    }

    /** An exact size measured elsewhere (format-picker probe) for [key]'s stream. */
    fun recordKnownTotal(key: String?, totalBytes: Long?) {
        val k = key?.takeIf { it.isNotBlank() } ?: return
        val total = totalBytes?.takeIf { it > 0L } ?: return
        val entry = entryFor(k)
        val known = entry.totalBytes
        if (known == null || total > known) entry.totalBytes = total
    }

    /** Records [count] bytes delivered starting at file offset [position]. */
    fun recordRead(key: String?, position: Long, count: Int) {
        val k = key?.takeIf { it.isNotBlank() } ?: return
        if (count <= 0 || position < 0L) return
        val entry = entryFor(k)
        synchronized(entry.intervals) {
            val start = position
            val end = position + count
            var mergedStart = start
            var mergedEnd = end
            val iterator = entry.intervals.iterator()
            while (iterator.hasNext()) {
                val range = iterator.next()
                if (range.first <= mergedEnd && mergedStart <= range.last + 1L) {
                    mergedStart = minOf(mergedStart, range.first)
                    mergedEnd = maxOf(mergedEnd, range.last + 1L)
                    iterator.remove()
                }
            }
            entry.intervals += mergedStart until mergedEnd
            entry.distinctBytes = entry.intervals.sumOf { it.last - it.first + 1L }
            // A read that reaches the known end proves the total even
            // when no header ever stated it (chunked response read to
            // completion).
            val total = entry.totalBytes
            if (total != null && mergedEnd > total) {
                entry.totalBytes = mergedEnd
            }
        }
    }

    /**
     * The stream was read to its end at [endPosition]: that offset
     * is the exact total, however the response was framed.
     */
    fun recordEnd(key: String?, endPosition: Long) {
        val k = key?.takeIf { it.isNotBlank() } ?: return
        if (endPosition <= 0L) return
        val entry = entryFor(k)
        val known = entry.totalBytes
        if (known == null || endPosition > known) entry.totalBytes = endPosition
    }

    /** Exact total for the first of [keys] that has one, else null. */
    fun totalBytesFor(keys: List<String?>): Long? =
        keys.firstNotNullOfOrNull { key ->
            key?.takeIf { it.isNotBlank() }?.let { entries[it]?.totalBytes }
        }?.takeIf { it > 0L }

    /**
     * Distinct bytes delivered for the first of [keys] that has any.
     * Keys are tried in order, never summed: the same bytes observed
     * above and below the cache are one stream, not two.
     */
    fun distinctBytesFor(keys: List<String?>): Long =
        keys.firstNotNullOfOrNull { key ->
            key?.takeIf { it.isNotBlank() }
                ?.let { entries[it]?.distinctBytes }
                ?.takeIf { it > 0L }
        } ?: 0L

    fun forget(key: String?) {
        if (!key.isNullOrBlank()) entries.remove(key)
    }

    fun clear() {
        entries.clear()
    }

    /** googlevideo's exact content length, carried in the URL itself. */
    private fun clenOf(url: String): Long? {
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

    private const val MAX_ENTRIES = 64
}
