package com.music.bitchord.download

import com.music.bitchord.data.Http
import com.music.bitchord.download.Mp4Boxes.boxes
import com.music.bitchord.download.Mp4Boxes.child
import com.music.bitchord.download.Mp4Boxes.find
import com.music.bitchord.download.Mp4Boxes.readU32
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream

/**
 * A manifest's segments joined back into one ordinary file, so a lossless
 * download is a `.flac` whether it stays in the app or is exported.
 *
 * [OfflineHls] and [OfflineDash] keep a manifest as a package only UMtify can
 * play, which is why [Downloads.routeFor][Downloads] used to decline a manifest
 * outright whenever "export downloads" was on — and declining sent the track to
 * YouTube. With Tidal answering every lossless request with a manifest, that
 * meant an exporting user who heard a 24-bit FLAC in the player got a 131kbps
 * AAC file on disk, with nothing in the log between the two:
 *
 * ```
 *   15:03:44  download: 'Katiya Karun' from Unified (P kuxhagra) at FLAC · 24-bit
 *   15:03:44  downloading Hmell3OeY5A as .m4a (131kbps audio/mp4; codecs="mp4a.40.2", Lossless)
 * ```
 *
 * The segments are CMAF: one initialisation segment and a run of `moof`+`mdat`
 * fragments. How they come back together depends on what is being filed:
 *
 *  - **`.flac`** — the samples *are* FLAC frames, and the sample entry's `dfLa`
 *    holds the stream's own metadata blocks, so the file is `fLaC`, those
 *    blocks, then every frame in order. That is a native FLAC any player opens,
 *    and the one [FlacTagger] tags. STREAMINFO's sample count is rewritten from
 *    the fragments' durations: without it Media3's FLAC reader cannot seek.
 *  - **`.m4a`** — init then fragments, verbatim, as a fragmented MP4. Each
 *    segment's own `styp`/`sidx` is dropped, since a per-segment index read as
 *    the whole file's is wrong; tagging then adds one index for the lot
 *    ([Mp4Sidx]).
 */
internal object ManifestFile {
    /** Guarded segment/manifest fetches — see Downloader.downloadClient. */
    private val guardedClient by lazy {
        com.music.bitchord.extensions.SafeNet.guardedClient(
            Http.client,
            exemptHost =
                com.music.bitchord.data.sources.SourceRegistry::isUserConfiguredMediaHost,
        )
    }


    /** The extensions this can produce; a manifest bound for anything else stays declined. */
    val EXTENSIONS = setOf("flac", "m4a")

    /**
     * Ceilings on what one fetch may pull into memory. Segments are held
     * whole (one at a time), so an unbounded `body.bytes()` is an OOM
     * waiting for a hostile or broken endpoint — a "segment" that is
     * really a multi-GB file. The caps sit far above anything real: a
     * manifest is a text index (8 MiB is ~100k segment lines), and even a
     * provider that ships a whole hi-res track as a single segment stays
     * well under 256 MiB.
     */
    private const val MAX_MANIFEST_BYTES = 8L * 1024 * 1024
    private const val MAX_SEGMENT_BYTES = 256L * 1024 * 1024

    /** A track manifest is tens to hundreds of fragments; thousands is a
     *  hostile or broken index, and each one is a request. */
    private const val MAX_SEGMENTS = 2_000

    /** Init + media ceiling for one track. Far above a hi-res track, far
     *  below "the manifest pointed at an archive". */
    private const val MAX_TOTAL_BYTES = 1024L * 1024 * 1024

    suspend fun write(
        cacheDir: File,
        url: String,
        headers: Map<String, String>,
        dash: Boolean,
        extension: String,
        sink: OutputStream,
        onProgress: (Long, Long) -> Unit,
    ): Unit = withContext(Dispatchers.IO) {
        // An inline data: DASH manifest (extension dash-flac) has
        // no manifest URL: its segment references resolve against
        // its <BaseURL> chain, validated when the extension
        // answered and guarded again at fetch.
        val inlineIndex = if (url.startsWith("data:application/dash+xml;base64,")) {
            com.music.bitchord.extensions.DashManifest.decodeBase64(url)
                ?: error("Invalid inline DASH manifest")
        } else {
            null
        }
        val base = url.toHttpUrlOrNull()
            ?: inlineIndex?.let {
                com.music.bitchord.extensions.DashManifest.effectiveBase(it)
            }
            ?: error("Invalid manifest URL")
        fun fetch(target: HttpUrl, maxBytes: Long, what: String): ByteArray {
            // The caller's headers (which may carry credentials) go only to
            // the manifest's own origin. A segment reference can point at
            // any host the index names; those get a bare request — segment
            // URLs are normally pre-signed in the query string anyway.
            val sameOrigin = target.scheme == base.scheme &&
                target.host == base.host && target.port == base.port
            val request = Request.Builder().url(target).apply {
                if (sameOrigin) {
                    headers.forEach { (name, value) -> header(name, value) }
                }
            }.build()
            return guardedClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) error("Segment failed (HTTP ${response.code})")
                val body = response.body ?: error("Empty segment")
                // Refuse up front when the length is declared, and count
                // while reading when it is not (or lies) — either way the
                // bytes in memory stay bounded by maxBytes.
                val declared = body.contentLength()
                if (declared > maxBytes) {
                    throw IOException("$what too large ($declared bytes, cap $maxBytes)")
                }
                val out = ByteArrayOutputStream(
                    declared.takeIf { it in 1..maxBytes }?.toInt() ?: DEFAULT_BUFFER_SIZE,
                )
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                var total = 0L
                body.byteStream().use { input ->
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        total += read
                        if (total > maxBytes) {
                            throw IOException("$what too large (over $maxBytes bytes)")
                        }
                        out.write(buffer, 0, read)
                    }
                }
                out.toByteArray()
            }
        }

        val index = inlineIndex
            ?: String(fetch(base, MAX_MANIFEST_BYTES, "Manifest"), Charsets.UTF_8)
        // DASH segment references resolve against the <BaseURL>
        // chain when declared, not only the manifest URL.
        val segmentBase = if (dash) {
            com.music.bitchord.extensions.DashManifest.effectiveBase(index)
                ?: base
        } else {
            base
        }
        val (initRef, mediaRefs) = if (dash) {
            OfflineDash.parse(index).let { it.initialization to it.media }
        } else {
            hlsSegments(index)
        }
        if (mediaRefs.size > MAX_SEGMENTS) {
            error("Manifest has too many segments (${mediaRefs.size}, cap $MAX_SEGMENTS)")
        }
        fun resolve(ref: String): HttpUrl = segmentBase.resolve(ref) ?: error("Invalid segment URL")
        val total = mediaRefs.size + 1L

        var fetchedBytes = 0L
        fun fetchSegment(ref: String): ByteArray {
            val bytes = fetch(resolve(ref), MAX_SEGMENT_BYTES, "Segment")
            fetchedBytes += bytes.size
            if (fetchedBytes > MAX_TOTAL_BYTES) {
                throw IOException("Manifest segments too large (over $MAX_TOTAL_BYTES bytes)")
            }
            return bytes
        }

        val init = fetchSegment(initRef)
        onProgress(1, total)
        // Lazy, so a hi-res track is never more than one segment in memory.
        val scope = coroutineContext
        val media = mediaRefs.asSequence().mapIndexed { i, ref ->
            scope.ensureActive()
            fetchSegment(ref).also { onProgress(i + 2L, total) }
        }

        assemble(cacheDir, extension, init, media, sink)
        sink.flush()
    }

    /** Everything after the fetching: [init] and [media] in, one [extension] file out. */
    internal fun assemble(cacheDir: File, extension: String, init: ByteArray, media: Sequence<ByteArray>, sink: OutputStream) {
        when (extension) {
            "flac" -> writeFlac(cacheDir, init, media, sink)
            "m4a" -> {
                sink.write(init)
                media.forEach { segment ->
                    boxes(segment).filter { it.type != "styp" && it.type != "sidx" }.forEach {
                        sink.write(segment, it.offset, it.size)
                    }
                }
            }
            else -> error("Can't save a .$extension from a manifest")
        }
    }

    /** The init segment and media segments of an HLS media playlist, refusing what [OfflineHls] refuses. */
    internal fun hlsSegments(playlist: String): Pair<String, List<String>> {
        if (!playlist.startsWith("#EXTM3U")) error("Invalid HLS playlist")
        if (playlist.contains("#EXT-X-KEY:") && !playlist.contains("METHOD=NONE")) {
            error("Encrypted HLS cannot be saved")
        }
        val init = Regex("""#EXT-X-MAP:.*URI="([^"]+)"""").find(playlist)?.groupValues?.get(1)
            ?: error("HLS playlist has no initialisation segment")
        val media = playlist.lineSequence().map(String::trim)
            .filter { it.isNotEmpty() && !it.startsWith('#') }
            .toList()
        if (media.isEmpty()) error("HLS playlist has no fragments")
        if (media.size > MAX_SEGMENTS) {
            error("HLS playlist has too many fragments (${media.size}, cap $MAX_SEGMENTS)")
        }
        return init to media
    }

    /**
     * FLAC-in-MP4 to native FLAC. The frames go to a temporary file first
     * because STREAMINFO, which comes before them, carries a total that is
     * only known once the last fragment is in — and a hi-res track is too
     * large to hold in memory while waiting for it.
     */
    private fun writeFlac(cacheDir: File, init: ByteArray, media: Sequence<ByteArray>, sink: OutputStream) {
        val trak = find(init, "moov", "trak") ?: error("Not an MP4 initialisation segment")
        val trackId = readU32(init, (child(init, trak, "tkhd") ?: error("No track header")).let {
            it.content + if (init[it.content].toInt() == 1) 20 else 12
        })
        val mdhd = find(init, "moov", "trak", "mdia", "mdhd") ?: error("No media header")
        val timescale = readU32(init, mdhd.content + if (init[mdhd.content].toInt() == 1) 20 else 12)
        val stsd = find(init, "moov", "trak", "mdia", "minf", "stbl", "stsd") ?: error("No sample description")
        // stsd: FullBox header and entry count, then the entries.
        val entry = boxes(init, stsd.content + 8, stsd.end).firstOrNull()
        if (entry?.type != "fLaC") error("Stream is ${entry?.type ?: "unknown"}, not FLAC")
        // AudioSampleEntry: 28 bytes of fields before its child boxes.
        val dfla = boxes(init, entry.content + 28, entry.end).firstOrNull { it.type == "dfLa" }
            ?: error("FLAC stream has no dfLa")
        val blocks = metadataBlocks(init.copyOfRange(dfla.content + 4, dfla.end))
        val trex = find(init, "moov", "mvex", "trex")
        val trexDuration = trex?.let { readU32(init, it.content + 12) } ?: 0L
        val trexSize = trex?.let { readU32(init, it.content + 16) } ?: 0L

        val frames = File.createTempFile("manifest-", ".flac", cacheDir)
        try {
            var ticks = 0L
            frames.outputStream().buffered().use { out ->
                media.forEach { segment ->
                    boxes(segment).filter { it.type == "moof" }.forEach { moof ->
                        val samples = Mp4Boxes.samples(segment, moof, trackId, trexDuration, trexSize)
                            ?: error("Unreadable FLAC fragment")
                        samples.forEach {
                            out.write(segment, it.offset, it.size)
                            ticks += it.duration
                        }
                    }
                }
            }
            if (ticks <= 0) error("Manifest held no audio")

            val info = blocks.first().second
            val rate = ((info[10].toLong() and 0xFF) shl 12) or ((info[11].toLong() and 0xFF) shl 4) or
                ((info[12].toLong() and 0xFF) shr 4)
            val totalSamples = if (timescale > 0 && rate > 0) ticks * rate / timescale else ticks
            info[13] = ((info[13].toInt() and 0xF0) or ((totalSamples shr 32).toInt() and 0x0F)).toByte()
            for (i in 0 until 4) info[14 + i] = (totalSamples shr (8 * (3 - i))).toByte()

            sink.write("fLaC".toByteArray(Charsets.ISO_8859_1))
            blocks.forEachIndexed { i, (type, body) ->
                val last = if (i == blocks.lastIndex) 0x80 else 0
                sink.write(byteArrayOf((last or type).toByte(), (body.size shr 16).toByte(), (body.size shr 8).toByte(), body.size.toByte()))
                sink.write(body)
            }
            frames.inputStream().use { it.copyTo(sink) }
        } finally {
            frames.delete()
        }
    }

    /** `dfLa`'s payload as (type, body) pairs, STREAMINFO first as FLAC requires. */
    private fun metadataBlocks(payload: ByteArray): List<Pair<Int, ByteArray>> {
        val out = mutableListOf<Pair<Int, ByteArray>>()
        var p = 0
        while (p + 4 <= payload.size) {
            val type = payload[p].toInt() and 0x7F
            val length = ((payload[p + 1].toInt() and 0xFF) shl 16) or
                ((payload[p + 2].toInt() and 0xFF) shl 8) or (payload[p + 3].toInt() and 0xFF)
            if (p + 4 + length > payload.size) break
            out += type to payload.copyOfRange(p + 4, p + 4 + length)
            val last = payload[p].toInt() and 0x80 != 0
            p += 4 + length
            if (last) break
        }
        if (out.firstOrNull()?.let { it.first == 0 && it.second.size == 34 } != true) error("FLAC stream has no STREAMINFO")
        return out
    }
}
