/*
 * Ported from Spotui (https://github.com/Spotui/Spotui) via Orpheon
 * (https://github.com/kota-zo/Orpheon, base/app/src/main/java/com/music/spotui/data/offline/DashFlacRemux.kt), GPL-3.0.
 */
package com.music.bitchord.extensions

import com.music.bitchord.data.DebugLog as Log
import com.music.bitchord.data.LosslessAudioProvider
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.util.Base64
import java.util.concurrent.Executors

/**
 * Downloads an MPEG-DASH stream of FLAC in fragmented MP4 (FLAC-in-ISOBMFF) and remuxes it
 * into a standard unencrypted `.flac` file without ffmpeg:
 *   1. extracts STREAMINFO from the init segment's `dfLa` box,
 *   2. concatenates every media segment's `mdat` payload (the FLAC frames),
 *   3. writes `fLaC` + STREAMINFO metadata block + frames.
 */
object DashFlacRemux {
    private const val TAG = "DashFlacRemux"
    private const val PARALLEL_SEGMENTS = 3
    private val mediaHttp = ExtensionMediaHttp(log = { Log.d(TAG, it) })

    /**
     * [streamUrlOrManifest] is either a `data:application/dash+xml;base64,...` URI,
     * raw `<MPD...>` XML text, or base64-encoded MPD XML.
     */
    fun download(
        streamUrlOrManifest: String,
        outFile: File,
        headers: Map<String, String> = emptyMap(),
        onProgress: ((Float) -> Unit)? = null,
    ): Boolean = runCatching {
        val mpd = mpdFromInput(streamUrlOrManifest) ?: return false
        // Every reference in the manifest (BaseURL chain included)
        // is checked before any segment fetch; templates resolve
        // against BaseURL instead of being fetched verbatim.
        runCatching { DashManifest.validate("dash-flac", mpd) }
            .onFailure { Log.w(TAG, "DASH manifest refused: ${it.message}") }
            .getOrElse { return false }
        val (initUrl, mediaTmpl) = DashManifest.segmentTemplates(mpd) ?: return false
        val startNumber = Regex("startNumber=\"(\\d+)\"").find(mpd)?.groupValues?.get(1)?.toIntOrNull() ?: 1
        val segCount = segmentCount(mpd)
        if (segCount <= 0) return false

        val initBytes = httpBytes(initUrl, headers) ?: return false
        val streamInfo = flacStreamInfoFromInit(initBytes) ?: return false

        outFile.parentFile?.mkdirs()
        BufferedOutputStream(FileOutputStream(outFile)).use { out ->
            out.write(byteArrayOf(0x66, 0x4c, 0x61, 0x43)) // "fLaC"
            out.write(0x80)
            out.write((streamInfo.size ushr 16) and 0xFF)
            out.write((streamInfo.size ushr 8) and 0xFF)
            out.write(streamInfo.size and 0xFF)
            out.write(streamInfo)

            val pool = Executors.newFixedThreadPool(PARALLEL_SEGMENTS)
            try {
                val numbers = (startNumber until startNumber + segCount).toList()
                var done = 0
                for (batch in numbers.chunked(PARALLEL_SEGMENTS * 2)) {
                    val parts = batch.map { n ->
                        pool.submit<ByteArray?> {
                            httpBytes(mediaTmpl.replace("\$Number$", n.toString()), headers)
                        }
                    }
                    for (p in parts) {
                        val bytes = p.get() ?: return false
                        writeMdatPayloads(bytes, out)
                        done++
                        onProgress?.invoke((done.toFloat() / segCount.toFloat()).coerceIn(0f, 1f))
                    }
                }
            } finally {
                pool.shutdownNow()
            }
        }
        Log.d(TAG, "DASH remuxed to unencrypted FLAC ($segCount segments)")
        true
    }.getOrElse {
        Log.w(TAG, "DASH remux failed: ${it.message}")
        runCatching { outFile.delete() }
        false
    }

    private fun mpdFromInput(input: String): String? = when {
        input.startsWith("data:application/dash+xml;base64,") ->
            runCatching { String(Base64.getMimeDecoder().decode(input.substringAfter("base64,"))) }.getOrNull()
        input.contains("<MPD") -> input
        else -> runCatching { String(Base64.getMimeDecoder().decode(input)) }
            .getOrNull()
            ?.takeIf { it.contains("<MPD") }
    }

    private fun segmentCount(mpd: String): Int {
        var total = 0
        for (m in Regex("<S\\b[^>]*/?>").findAll(mpd)) {
            total += 1 + (Regex("\\br=\"(\\d+)\"").find(m.value)?.groupValues?.get(1)?.toIntOrNull() ?: 0)
        }
        return total
    }

    private fun flacStreamInfoFromInit(init: ByteArray): ByteArray? {
        val tag = byteArrayOf(0x64, 0x66, 0x4c, 0x61) // "dfLa"
        val k = indexOf(init, tag)
        if (k < 0 || k + 12 > init.size) return null
        val len = ((init[k + 9].toInt() and 0xFF) shl 16) or
            ((init[k + 10].toInt() and 0xFF) shl 8) or (init[k + 11].toInt() and 0xFF)
        if (len <= 0 || k + 12 + len > init.size) return null
        return init.copyOfRange(k + 12, k + 12 + len)
    }

    private fun writeMdatPayloads(seg: ByteArray, out: OutputStream) {
        var i = 0
        while (i + 8 <= seg.size) {
            var size = ((seg[i].toLong() and 0xFF) shl 24) or ((seg[i + 1].toLong() and 0xFF) shl 16) or
                ((seg[i + 2].toLong() and 0xFF) shl 8) or (seg[i + 3].toLong() and 0xFF)
            var hdr = 8
            if (size == 1L) {
                if (i + 16 > seg.size) break
                size = (0..7).fold(0L) { acc, b -> (acc shl 8) or (seg[i + 8 + b].toLong() and 0xFF) }
                hdr = 16
            } else if (size == 0L) {
                size = (seg.size - i).toLong()
            }
            if (size < hdr) break
            if (seg[i + 4] == 0x6D.toByte() && seg[i + 5] == 0x64.toByte() &&
                seg[i + 6] == 0x61.toByte() && seg[i + 7] == 0x74.toByte()
            ) {
                out.write(seg, i + hdr, (size - hdr).toInt())
            }
            i += size.toInt()
        }
    }

    private fun httpBytes(url: String, headers: Map<String, String>): ByteArray? = runCatching {
        mediaHttp.open(
            url = url,
            headers = headers,
            fixed = mapOf("User-Agent" to LosslessAudioProvider.BROWSER_USER_AGENT),
            timeoutMs = 30_000,
        ).use { opened ->
            if (opened.response.code !in 200..299) null else opened.response.body.bytes()
        }
    }.getOrNull()


    private fun indexOf(haystack: ByteArray, needle: ByteArray): Int {
        outer@ for (i in 0..haystack.size - needle.size) {
            for (j in needle.indices) if (haystack[i + j] != needle[j]) continue@outer
            return i
        }
        return -1
    }
}
