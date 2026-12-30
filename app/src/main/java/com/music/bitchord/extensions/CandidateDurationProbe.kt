package com.music.bitchord.extensions

import java.util.concurrent.ConcurrentHashMap
import okhttp3.OkHttpClient
import okhttp3.Request
import kotlin.math.abs

/**
 * Host-side duration verification for identity-less extension
 * answers. An extension that states no title/artist/ISRC/duration
 * cannot be trusted on its word, but rejecting it outright killed
 * correct lossless from every third-party script. Instead the host
 * measures the candidate itself: FLAC STREAMINFO total-samples,
 * MP4 mvhd, or DASH manifest duration. Stated size over stated
 * bitrate is not evidence — both numbers are the extension's own
 * claim, and a fabricated pair rescues any wrong track — so it
 * is never used. Measured duration within the user's Track length
 * tolerance of the target is positive evidence; a contradiction
 * rejects; unverifiable stays rejected with a named reason.
 */
object CandidateDurationProbe {

    private val cache = ConcurrentHashMap<String, Long>()
    private val client: OkHttpClient by lazy {
        SafeNet.guardedClient(OkHttpClient())
    }

    /** Measured duration ms, or null when it cannot be measured. */
    fun measureMs(
        url: String?,
        headers: Map<String, String>,
        manifestBase64: String?,
        sizeBytes: Long?,
        bitrateKbps: Int?,
        timeoutMs: Long = 4_000L,
    ): Long? {
        manifestBase64?.let { dashDurationMs(it)?.let { ms -> return ms } }
        // sizeBytes/bitrateKbps are accepted for signature
        // compatibility and deliberately ignored: stated figures
        // are not measured evidence.
        val clean = url?.trim().orEmpty()
        if (!clean.startsWith("https://") && !clean.startsWith("http://")) {
            return null
        }
        cache[clean]?.let { return it }
        val measured = runCatching { probeHead(clean, headers, timeoutMs) }
            .getOrNull() ?: return null
        if (cache.size > 256) cache.clear()
        cache[clean] = measured
        return measured
    }

    private fun probeHead(
        url: String,
        headers: Map<String, String>,
        timeoutMs: Long,
    ): Long? {
        val request = Request.Builder().url(url)
            .header("Range", "bytes=0-65535")
            .apply {
                headers.forEach { (k, v) ->
                    if (!k.equals("Range", true)) header(k, v)
                }
            }
            .build()
        val call = client.newCall(request)
        call.timeout().timeout(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
        call.execute().use { response ->
            if (!response.isSuccessful && response.code != 206) return null
            // Hard byte cap: a server ignoring Range must not make
            // the probe download a whole FLAC into memory. The
            // headers judged here live in the first 64 KiB.
            val bytes = readCapped(response.body, MAX_PROBE_BYTES)
                ?: return null
            return flacDurationMs(bytes) ?: mp4DurationMs(bytes)
        }
    }

    /** Probe read ceiling, matching the Range ask. */
    internal const val MAX_PROBE_BYTES = 65_536

    /** At most [cap] bytes of [body]; null when there is no body. */
    internal fun readCapped(
        body: okhttp3.ResponseBody?,
        cap: Int,
    ): ByteArray? {
        val source = body?.source() ?: return null
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8_192)
        var remaining = cap
        while (remaining > 0) {
            val read = source.read(
                buffer, 0, minOf(buffer.size, remaining),
            )
            if (read < 0) break
            out.write(buffer, 0, read)
            remaining -= read
        }
        return out.toByteArray()
    }

    /** FLAC STREAMINFO: sample rate + 36-bit total samples. */
    internal fun flacDurationMs(b: ByteArray): Long? {
        if (b.size < 42) return null
        if (!(b[0] == 'f'.code.toByte() && b[1] == 'L'.code.toByte() &&
                b[2] == 'a'.code.toByte() && b[3] == 'C'.code.toByte())
        ) {
            return null
        }
        // First metadata block must be STREAMINFO (type 0).
        if ((b[4].toInt() and 0x7f) != 0) return null
        val rate = ((b[18].toInt() and 0xff) shl 12) or
            ((b[19].toInt() and 0xff) shl 4) or
            ((b[20].toInt() and 0xf0) ushr 4)
        if (rate <= 0) return null
        val total = ((b[21].toLong() and 0x0f) shl 32) or
            ((b[22].toLong() and 0xff) shl 24) or
            ((b[23].toLong() and 0xff) shl 16) or
            ((b[24].toLong() and 0xff) shl 8) or
            (b[25].toLong() and 0xff)
        if (total <= 0) return null
        return total * 1000L / rate
    }

    /** MP4 mvhd timescale/duration, when moov sits in the head. */
    internal fun mp4DurationMs(b: ByteArray): Long? {
        val idx = indexOf(b, "mvhd".toByteArray())
        if (idx < 0 || idx + 32 > b.size) return null
        val version = b[idx + 4].toInt()
        fun u32(off: Int): Long =
            ((b[off].toLong() and 0xff) shl 24) or
                ((b[off + 1].toLong() and 0xff) shl 16) or
                ((b[off + 2].toLong() and 0xff) shl 8) or
                (b[off + 3].toLong() and 0xff)
        return if (version == 1) {
            if (idx + 40 > b.size) return null
            val scale = u32(idx + 24)
            val dur = (u32(idx + 28) shl 32) or u32(idx + 32)
            if (scale > 0 && dur > 0) dur * 1000L / scale else null
        } else {
            val scale = u32(idx + 16)
            val dur = u32(idx + 20)
            if (scale > 0 && dur > 0) dur * 1000L / scale else null
        }
    }

    internal fun dashDurationMs(manifestBase64: String): Long? {
        val xml = runCatching {
            String(
                java.util.Base64.getMimeDecoder().decode(
                    manifestBase64.substringAfter("base64,", manifestBase64),
                ),
            )
        }.getOrNull() ?: return null
        val m = Regex("""mediaPresentationDuration="PT(?:(\d+)H)?(?:(\d+)M)?([\d.]+)S"""")
            .find(xml) ?: return null
        val h = m.groupValues[1].toLongOrNull() ?: 0L
        val min = m.groupValues[2].toLongOrNull() ?: 0L
        val sec = m.groupValues[3].toDoubleOrNull() ?: return null
        val ms = ((h * 3600 + min * 60) * 1000 + sec * 1000).toLong()
        return ms.takeIf { it > 0 }
    }

    private fun indexOf(b: ByteArray, needle: ByteArray): Int {
        outer@ for (i in 0..b.size - needle.size) {
            for (j in needle.indices) {
                if (b[i + j] != needle[j]) continue@outer
            }
            return i
        }
        return -1
    }

    fun withinTolerance(measuredMs: Long, targetMs: Long, toleranceSec: Int): Boolean =
        targetMs > 0 && abs(measuredMs - targetMs) <=
            toleranceSec.coerceIn(1, 30) * 1000L
}
