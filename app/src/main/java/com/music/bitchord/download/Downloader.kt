package com.music.bitchord.download

import com.music.bitchord.data.DebugLog as Log
import com.music.bitchord.data.Http
import com.music.bitchord.data.innertube.PlayerClient
import com.music.bitchord.data.innertube.StreamResolver
import com.music.bitchord.data.sources.StreamFormat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.Locale
import kotlin.coroutines.coroutineContext

internal class DownloadHttpException(val code: Int, message: String) : IllegalStateException(message)

internal class InvalidFlacHeaderException(message: String) : IllegalStateException(message)

/**
 * Pulls a resolved stream onto disk.
 *
 * Two things here are not obvious and both are load-bearing:
 *
 *  - **Bounded ranges, not one long GET.** googlevideo paces a continuous
 *    response down to roughly playback speed — about 15kB/s, against 5.7MB/s
 *    for the same bytes asked for as ranges. That is the difference between a
 *    four-minute track saving in a second and saving in four minutes, and it is
 *    the same finding [ChunkedDataSource][com.music.bitchord.playback.ChunkedDataSource]
 *    exists for.
 *  - **The client's own headers.** googlevideo bakes the identity that minted a
 *    URL into it as `c=`/`cver=` and compares that against the headers of the
 *    request that comes back for the bytes. Fetching with anything else is a
 *    403 — so the fetch is dressed as whatever the URL says made it, which
 *    [PlayerClient.forStreamUrl] can recover from the URL alone.
 *
 * Sequential rather than parallel. Ranges are served at line rate, and a
 * typical AAC track is four megabytes: splitting that across connections buys
 * nothing a user could perceive and costs the temp files and reassembly that a
 * cancelled download would then have to clean up.
 *
 * None of the above is true of a stream from a configured source rather than
 * from YouTube, which is what [fetchDirect] is for.
 */
object Downloader {

    private const val TAG = "BitChord"

    /** Matches the range size read-ahead settled on; large enough to amortise, small enough to cancel promptly. */
    private const val CHUNK_BYTES = 2L * 1024 * 1024

    private const val BUFFER_BYTES = 64 * 1024

    /**
     * Coalesces per-read progress callbacks. Reads land every 64KB, so an
     * unthrottled callback fires hundreds of times per track and each one
     * copies the downloads map and republishes UI state. Emit at most every
     * 200ms, or sooner once the fraction has moved by
     * [PROGRESS_MIN_FRACTION_STEP] so a fast transfer still animates. The
     * first callback, a restart (written moving backwards on a retry), and
     * completion (written reaching total) always emit immediately, so the
     * bar never sits stale at the start or short of full at the end.
     * Errors need no handling here: they throw past this and the caller
     * publishes the failure state itself, unthrottled.
     */
    private class ProgressThrottle(
        private val onProgress: (written: Long, total: Long) -> Unit,
    ) {
        private var lastWritten = -1L
        private var lastTotal = -1L
        private var lastEmitNanos = 0L

        fun emit(written: Long, total: Long) {
            if (total <= 0L) return
            val now = System.nanoTime()
            val fractionStep = if (lastTotal == total && lastWritten >= 0L) {
                (written - lastWritten).toDouble() / total.toDouble()
            } else {
                Double.MAX_VALUE
            }
            val due = lastWritten < 0L ||
                written < lastWritten ||
                written >= total ||
                fractionStep >= PROGRESS_MIN_FRACTION_STEP ||
                now - lastEmitNanos >= PROGRESS_MIN_INTERVAL_NANOS
            if (!due) return
            lastWritten = written
            lastTotal = total
            lastEmitNanos = now
            onProgress(written, total)
        }
    }

    private const val PROGRESS_MIN_INTERVAL_NANOS = 200_000_000L
    private const val PROGRESS_MIN_FRACTION_STEP = 0.01

    /**
     * Fetch all of [stream] into [sink].
     *
     * @param maxKbps the ceiling [stream] was resolved under, needed again for
     *   the re-resolve below. Resolving at a different one would pick a
     *   different rung of the selected audio ladder, and the length check that guards the
     *   resume would then fail a retry that had nothing wrong with it.
     * @param requireM4a whether a re-resolve must remain AAC-in-MP4 for an
     *   exported Music-folder destination.
     * @param onProgress called as bytes land, with the running total and the
     *   full size. Never called with a total of zero.
     * @return how many bytes were written.
     */
    suspend fun fetch(
        videoId: String,
        stream: StreamResolver.Stream,
        maxKbps: Int,
        requireM4a: Boolean,
        sink: OutputStream,
        onProgress: (written: Long, total: Long) -> Unit,
    ): Long = withContext(Dispatchers.IO) {
        var url = stream.url
        val total = contentLength(url) ?: error("Track unavailable: no length to fetch")

        var position = 0L
        var reresolved = false
        val buffer = ByteArray(BUFFER_BYTES)
        val progress = ProgressThrottle(onProgress)

        while (position < total) {
            coroutineContext.ensureActive()
            val length = minOf(CHUNK_BYTES, PlayerClient.rangeBytesFor(url), total - position)

            val response = try {
                open(url, position, length)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "range at $position failed for $videoId: ${e.message}")
                throw e
            }

            // A URL that served its opening and then refuses is the one failure
            // worth a second attempt: it means the identity behind it has been
            // stood down mid-download, not that the track is gone. Telling the
            // resolver is what stops the next track failing the same way.
            if (response.code in REFUSAL_CODES) {
                response.close()
                StreamResolver.onPlaybackRefused(url, response.code)
                if (reresolved) error("Download refused after ${position}B (HTTP ${response.code})")
                reresolved = true
                Log.w(TAG, "re-resolving $videoId after HTTP ${response.code} at $position")
                val replacement =
                    StreamResolver.resolveForDownload(videoId, maxKbps, requireM4a)
                // Same length is not same rendition: a different codec
                // or bitrate at the same byte count splices just as
                // unplayably as a different length.
                if (replacement.mimeType != stream.mimeType ||
                    replacement.kbps != stream.kbps
                ) {
                    error("The stream changed mid-download — try again")
                }
                url = replacement.url
                // Resolving again re-runs the whole client walk, and a
                // different client can answer with a different format. Resuming
                // one stream into the middle of another produces a file that is
                // the right length and unplayable, so a length that has moved
                // is a failure rather than something to work around.
                if (contentLength(url) != total) error("The stream changed mid-download — try again")
                continue
            }

            response.use {
                if (it.code !in 200..299) error("Download failed (HTTP ${it.code})")
                // A ranged request answered 200 is the whole file from
                // byte 0; writing it at a nonzero position splices the
                // opening into the middle. Likewise a 206 whose
                // Content-Range starts elsewhere is not the slice asked
                // for. Either is a failure, never bytes to write.
                if (position > 0L && it.code != 206) {
                    error("Download range at ${position}B answered HTTP ${it.code}, not 206")
                }
                if (it.code == 206 && contentRangeStart(it.header("Content-Range")) != position) {
                    error(
                        "Download range at ${position}B answered Content-Range " +
                            "${it.header("Content-Range")}",
                    )
                }
                val body = it.body ?: error("Download failed: empty response")
                val source = body.byteStream()
                var readForChunk = 0L
                while (readForChunk < length) {
                    coroutineContext.ensureActive()
                    val wanted = minOf(buffer.size.toLong(), length - readForChunk).toInt()
                    val read = source.read(buffer, 0, wanted)
                    if (read == -1) break
                    sink.write(buffer, 0, read)
                    readForChunk += read
                    position += read
                    progress.emit(position, total)
                }
                // A range that stops short is not fatal on its own — the next
                // pass simply asks for what is left — but one that yields
                // nothing at all would loop here forever.
                if (readForChunk == 0L) error("Download stalled at ${position}B")
            }
        }

        sink.flush()
        position
    }

    /**
     * Guarded against private-address targets (extension/addon/
     * module-returned URLs and their redirect hops); hosts the
     * user configured themselves stay reachable on the LAN.
     */
    private val downloadClient by lazy {
        com.music.bitchord.extensions.SafeNet.guardedClient(
            Http.client.newBuilder()
                .retryOnConnectionFailure(true)
                .connectTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
                .writeTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
                .build(),
            exemptHost =
                com.music.bitchord.data.sources.SourceRegistry::isUserConfiguredMediaHost,
        )
    }

    /**
     * Fetch all of [url] into [sink], for a stream that isn't googlevideo's.
     *
     * Deliberately not a parameterised [fetch], on two counts that both matter:
     *
     *  - **One GET, not ranges.** The chunk loop above exists to defeat
     *    googlevideo's pacing, and nothing else paces bytes that way. Worse, a
     *    server that ignores `Range` answers 200 with the whole file rather
     *    than 206 with the slice asked for — and that loop would then write the
     *    opening of the file into the middle of the output and commit something
     *    the right length and unplayable.
     *  - **The source's own headers.** A source hands them over alongside the
     *    URL — see [SourceStream.headers][com.music.bitchord.data.sources.SourceStream.headers]
     *    — and they are whatever that server binds its links to. The
     *    [PlayerClient] identity [fetch] recovers from a googlevideo URL means
     *    nothing here.
     *
     * There is no re-resolve on a refusal either. [fetch] has one because a
     * googlevideo URL is minted against a session that can be stood down
     * mid-download; a source's URL that stops working has a server behind it
     * with its own reasons, and the caller falling back to YouTube is a better
     * answer than asking again.
     *
     * @param onProgress called as bytes land, and only when the response stated
     *   a length to measure against — an unstated one leaves the progress
     *   indeterminate rather than dividing by zero.
     * @return how many bytes were written.
     */
    suspend fun fetchDirect(
        url: String,
        headers: Map<String, String>,
        sink: OutputStream,
        onProgress: (written: Long, total: Long) -> Unit,
    ): Long = withContext(Dispatchers.IO) {
        val safeUrl = com.music.bitchord.data.LosslessAudioProvider.forceHttps(url)
        fun buildRequest(reqHeaders: Map<String, String>, resumeFrom: Long = 0L) = Request.Builder().url(safeUrl)
            .apply {
                if (reqHeaders.none { it.key.equals("User-Agent", ignoreCase = true) }) {
                    header("User-Agent", com.music.bitchord.data.LosslessAudioProvider.BROWSER_USER_AGENT)
                }
                reqHeaders.forEach { (name, value) -> header(name, value) }
                if (resumeFrom > 0L) {
                    header("Range", "bytes=$resumeFrom-")
                }
            }
            .build()

        var written = 0L
        var total: Long? = null
        val buffer = ByteArray(BUFFER_BYTES)
        val progress = ProgressThrottle(onProgress)
        var attempt = 0
        val maxAttempts = 3

        while (attempt < maxAttempts) {
            attempt++
            val resumeOffset = written
            val req = buildRequest(headers, resumeFrom = resumeOffset)
            try {
                var response = downloadClient.newCall(req).execute()
                if ((response.code == 403 || response.code == 401) &&
                    headers.none { it.key.equals("User-Agent", ignoreCase = true) }
                ) {
                    response.close()
                    val retryHeaders = headers + ("User-Agent" to com.music.bitchord.data.LosslessAudioProvider.BROWSER_USER_AGENT)
                    response = downloadClient.newCall(buildRequest(retryHeaders, resumeFrom = resumeOffset)).execute()
                }
                // A resume must be answered 206 starting exactly at the
                // offset already written. A 200 is the file from byte 0
                // and any other 206 start splices two offsets together;
                // neither is safe to append.
                if (resumeOffset > 0L &&
                    (response.code != 206 ||
                        contentRangeStart(response.header("Content-Range")) != resumeOffset)
                ) {
                    val code = response.code
                    val range = response.header("Content-Range")
                    response.close()
                    error(
                        "Stream does not support mid-download resume at ${resumeOffset}B " +
                            "(HTTP $code, Content-Range $range)",
                    )
                }

                response.use { resp ->
                    if (resp.code !in 200..299) error("Download failed (HTTP ${resp.code})")
                    val body = resp.body ?: error("Download failed: empty response")
                    val statedTotal = resp.header("Content-Range")
                        ?.substringAfter('/', "")
                        ?.trim()
                        ?.toLongOrNull()
                        ?.takeIf { it > 0 }
                    if (total != null && statedTotal != null && statedTotal != total) {
                        error(
                            "Stream total changed mid-download " +
                                "(${total}B to ${statedTotal}B)",
                        )
                    }
                    if (total == null) {
                        total = resp.header("Content-Range")
                            ?.substringAfter('/', "")
                            ?.trim()
                            ?.toLongOrNull()
                            ?.takeIf { it > 0 }
                            // On a resume Content-Length is the remainder,
                            // not the whole file.
                            ?: resp.header("Content-Length")?.toLongOrNull()
                                ?.takeIf { it > 0 }
                                ?.let { resumeOffset + it }
                    }
                    val source = body.byteStream()
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = source.read(buffer)
                        if (read == -1) break
                        val expected = total
                        if (expected != null && written + read > expected) {
                            error(
                                "Download sent more than the stated ${expected}B " +
                                    "at ${written}B",
                            )
                        }
                        sink.write(buffer, 0, read)
                        written += read
                        total?.let { t -> progress.emit(written, t) }
                    }
                }
                break
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val transient = e is java.io.IOException && attempt < maxAttempts
                if (!transient) throw e
                Log.w(TAG, "transient download error on attempt $attempt at ${written}B, retrying: ${e.message}")
            }
        }

        sink.flush()
        val expected = total
        val toleranceBytes = expected?.let { maxOf(4096L, it / 200L) } ?: 0L
        if (expected != null && written < expected - toleranceBytes) {
            error("Download stopped at ${written}B of $expected — try again")
        } else if (expected != null && written < expected) {
            Log.w(TAG, "minor Content-Length variance (${written}B vs ${expected}B); accepting completed stream")
        }
        if (written == 0L) error("Download failed: nothing was sent")
        Log.d(TAG, "fetched ${written}B directly")
        written
    }

    /**
     * Downloads a direct audio URL into [partFile] with HTTP `Range: bytes=<downloaded>-` resume,
     * rejecting HTML/JSON error pages, verifying `Content-Length` match, and checking the `fLaC`
     * magic header (`0x66 0x4C 0x61 0x43`) for `.flac` files before rename/commit.
     */
    suspend fun fetchDirectToPart(
        url: String,
        headers: Map<String, String>,
        partFile: File,
        expectedExtension: String,
        onProgress: (written: Long, total: Long) -> Unit,
    ): Long = withContext(Dispatchers.IO) {
        val safeUrl = com.music.bitchord.data.LosslessAudioProvider.forceHttps(url)
        val existingBytes = if (partFile.exists()) partFile.length() else 0L
        // Identity of the rendition the part came from, written beside
        // it on the attempt that created it. A part with no sidecar
        // (older build) resumes on offset evidence alone, as before.
        val storedIdentity = if (existingBytes > 0L) {
            readResumeIdentity(partFile)
        } else {
            resumeSidecar(partFile).delete()
            null
        }
        val reqBuilder = Request.Builder().url(safeUrl).apply {
            if (headers.none { it.key.equals("User-Agent", ignoreCase = true) }) {
                header("User-Agent", com.music.bitchord.data.LosslessAudioProvider.BROWSER_USER_AGENT)
            }
            headers.forEach { (name, value) -> header(name, value) }
            if (existingBytes > 0L) {
                header("Range", "bytes=$existingBytes-")
                storedIdentity?.etag?.let { header("If-Range", it) }
            }
        }

        val response = downloadClient.newCall(reqBuilder.build()).execute()
        var expectedTotal: Long? = null
        var written = existingBytes
        val progress = ProgressThrottle(onProgress)

        response.use { resp ->
            val ct = resp.header("Content-Type")?.lowercase(Locale.ROOT).orEmpty()
            if (ct.startsWith("text/html") ||
                ct.startsWith("application/json") ||
                ct.startsWith("application/xml") ||
                ct.startsWith("text/plain")
            ) {
                discardPartAndIdentity(partFile)
                throw InvalidFlacHeaderException("Unexpected non-audio response ($ct)")
            }

            if (resp.code == 416) {
                val rangeTotal = resp.header("Content-Range")
                    ?.substringAfter('/', "")
                    ?.trim()
                    ?.toLongOrNull()
                if (rangeTotal != null && rangeTotal > 0L && existingBytes == rangeTotal &&
                    resumeAppendAllowed(
                        storedIdentity?.total, storedIdentity?.etag,
                        storedIdentity?.extension, rangeTotal,
                        resp.header("ETag"), expectedExtension,
                    )
                ) {
                    expectedTotal = rangeTotal
                    progress.emit(existingBytes, rangeTotal)
                } else {
                    throw DownloadHttpException(416, "Download failed (HTTP 416)")
                }
            } else if (resp.code !in 200..299) {
                throw DownloadHttpException(resp.code, "Download failed (HTTP ${resp.code})")
            } else {
                val body = resp.body ?: throw IOException("Download failed: empty response")
                // Resuming a part requires a 206 starting exactly where
                // the part ends. A 200 (Range ignored) or a 206 from any
                // other offset would splice two offsets into one file;
                // refuse rather than append or silently restart over a
                // part another attempt may still resume.
                if (existingBytes > 0L &&
                    (resp.code != 206 ||
                        contentRangeStart(resp.header("Content-Range")) != existingBytes)
                ) {
                    // A 200 means Range was ignored and this server will
                    // never resume: drop the part so the caller's retry
                    // starts fresh and can take the whole-file answer,
                    // instead of failing every attempt at the same offset.
                    if (resp.code == 200) discardPartAndIdentity(partFile)
                    throw IOException(
                        "Stream does not support resume at ${existingBytes}B " +
                            "(HTTP ${resp.code}, Content-Range ${resp.header("Content-Range")})",
                    )
                }
                if (resp.code == 206 &&
                    contentRangeStart(resp.header("Content-Range")) != existingBytes
                ) {
                    throw IOException(
                        "Stream answered Content-Range ${resp.header("Content-Range")} " +
                            "for offset ${existingBytes}B",
                    )
                }
                val appending = existingBytes > 0L
                if (appending) {
                    val rangeTotal = resp.header("Content-Range")
                        ?.substringAfter('/', "")
                        ?.trim()
                        ?.toLongOrNull()
                        ?.takeIf { it > 0L }
                    val contentLen = resp.header("Content-Length")?.toLongOrNull()?.takeIf { it > 0L }
                    expectedTotal = rangeTotal ?: contentLen?.let { existingBytes + it }
                } else {
                    // Fresh transfer from offset 0. A 206 here is a slice:
                    // its Content-Length is the slice, so the whole-file
                    // total must come from Content-Range when present, or
                    // a short slice would pass as a complete file.
                    written = 0L
                    expectedTotal = resp.header("Content-Range")
                        ?.substringAfter('/', "")
                        ?.trim()
                        ?.toLongOrNull()
                        ?.takeIf { it > 0L }
                        ?: resp.header("Content-Length")?.toLongOrNull()?.takeIf { it > 0L }
                }

                // Offset agreement is not rendition agreement: refuse
                // to append a different total/ETag/extension onto the
                // part, and drop it so the retry starts fresh instead
                // of splicing or failing at the same offset forever.
                if (appending && storedIdentity != null &&
                    !resumeAppendAllowed(
                        storedIdentity.total, storedIdentity.etag,
                        storedIdentity.extension, expectedTotal,
                        resp.header("ETag"), expectedExtension,
                    )
                ) {
                    discardPartAndIdentity(partFile)
                    throw IOException(
                        "Stream changed since the partial download; " +
                            "discarding the partial to restart cleanly",
                    )
                }
                partFile.parentFile?.mkdirs()
                // Record identity before bytes move, so a crash or a
                // transient failure mid-transfer leaves a resumable
                // part that still knows which rendition it belongs to.
                writeResumeIdentity(
                    partFile,
                    ResumeIdentity(
                        total = expectedTotal ?: storedIdentity?.total,
                        etag = resp.header("ETag") ?: storedIdentity?.etag,
                        extension = expectedExtension,
                    ),
                )
                FileOutputStream(partFile, appending).use { out ->
                    val buffer = ByteArray(BUFFER_BYTES)
                    val source = body.byteStream()
                    var verifiedStart = appending && existingBytes >= 4L
                    val isFlac = expectedExtension.equals("flac", ignoreCase = true)
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = source.read(buffer)
                        if (read == -1) break
                        val expected = expectedTotal
                        if (expected != null && written + read > expected) {
                            throw IOException(
                                "Download sent more than the stated ${expected}B " +
                                    "at ${written}B",
                            )
                        }
                        if (!verifiedStart && isFlac && written == 0L && read >= 4) {
                            if (!hasFlacMagic(buffer)) {
                                out.close()
                                discardPartAndIdentity(partFile)
                                throw InvalidFlacHeaderException("Downloaded stream is not valid FLAC")
                            }
                            verifiedStart = true
                        }
                        out.write(buffer, 0, read)
                        written += read
                        expectedTotal?.let { t -> progress.emit(written, t) }
                    }
                    out.flush()
                }
            }
        }

        val finalSize = partFile.length()
        if (finalSize <= 0L) {
            discardPartAndIdentity(partFile)
            throw IOException("Download failed: nothing was sent")
        }
        val expected = expectedTotal
        if (expected != null && expected > 0L && finalSize != expected) {
            throw IOException("Download stopped at ${finalSize}B of $expected")
        }
        verifyAudioPartFile(partFile, expectedExtension)
        resumeSidecar(partFile).delete()
        Log.d(TAG, "fetched ${finalSize}B directly into ${partFile.name}")
        finalSize
    }

    /** Verifies downloaded audio bytes are non-empty and `.flac` files start with `fLaC` (`0x66 0x4C 0x61 0x43`). */
    fun verifyAudioPartFile(file: File, extension: String) {
        if (!file.exists() || file.length() <= 0L) {
            discardPartAndIdentity(file)
            throw IOException("Downloaded file is empty")
        }
        if (extension.equals("flac", ignoreCase = true)) {
            val head = ByteArray(4)
            val read = runCatching { file.inputStream().use { it.read(head) } }.getOrDefault(0)
            if (read < 4 || !hasFlacMagic(head)) {
                discardPartAndIdentity(file)
                throw InvalidFlacHeaderException("Downloaded FLAC failed fLaC header verification")
            }
        }
    }

    /**
     * Whether appending to a part is safe: the rendition answering now
     * must be the rendition the part came from. A retry re-resolves and
     * can land on a different source/quality under the same extension;
     * appending its bytes at the old offset splices two files into one
     * that passes size and header checks. Total and ETag are the
     * identity available; a positive disagreement on either refuses.
     */
    internal fun resumeAppendAllowed(
        storedTotal: Long?,
        storedEtag: String?,
        storedExtension: String?,
        responseTotal: Long?,
        responseEtag: String?,
        extension: String,
    ): Boolean {
        if (storedExtension != null &&
            !storedExtension.equals(extension, ignoreCase = true)
        ) return false
        if (storedTotal != null && storedTotal > 0L &&
            responseTotal != null && responseTotal > 0L &&
            storedTotal != responseTotal
        ) return false
        if (!storedEtag.isNullOrBlank() && !responseEtag.isNullOrBlank() &&
            storedEtag != responseEtag
        ) return false
        return true
    }

    private data class ResumeIdentity(
        val total: Long?,
        val etag: String?,
        val extension: String?,
    )

    private fun resumeSidecar(partFile: File): File =
        File(partFile.path + DownloadStore.RESUME_SIDECAR_SUFFIX)

    private fun readResumeIdentity(partFile: File): ResumeIdentity? = runCatching {
        val sidecar = resumeSidecar(partFile)
        if (!sidecar.isFile) return null
        val fields = sidecar.readLines().mapNotNull { line ->
            val key = line.substringBefore('=', "")
            val value = line.substringAfter('=', "")
            if (key.isEmpty()) null else key to value
        }.toMap()
        ResumeIdentity(
            total = fields["total"]?.toLongOrNull()?.takeIf { it > 0L },
            etag = fields["etag"]?.takeIf { it.isNotBlank() },
            extension = fields["ext"]?.takeIf { it.isNotBlank() },
        )
    }.getOrNull()

    private fun writeResumeIdentity(partFile: File, identity: ResumeIdentity) {
        runCatching {
            resumeSidecar(partFile).writeText(
                buildString {
                    identity.total?.let { append("total=").append(it).append('\n') }
                    identity.etag?.let { append("etag=").append(it).append('\n') }
                    identity.extension?.let { append("ext=").append(it).append('\n') }
                },
            )
        }
    }

    private fun discardPartAndIdentity(partFile: File) {
        partFile.delete()
        resumeSidecar(partFile).delete()
    }

    private fun hasFlacMagic(bytes: ByteArray): Boolean =
        bytes.size >= 4 &&
            bytes[0] == 0x66.toByte() &&
            bytes[1] == 0x4C.toByte() &&
            bytes[2] == 0x61.toByte() &&
            bytes[3] == 0x43.toByte()

    /**
     * Verify that a source URL is a file in the container it advertised before
     * it is allowed to become a download route.
     *
     * Some module backends label an HLS master playlist as FLAC. Downloading
     * that text faithfully produces a tiny `.flac` which no player can open;
     * rejecting it here lets the ordinary YouTube fallback take over instead.
     */
    suspend fun isDirectAudioFile(
        url: String,
        headers: Map<String, String>,
        format: StreamFormat,
    ): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val request = Request.Builder().url(url)
                .header("Range", "bytes=0-31")
                .apply { headers.forEach { (name, value) -> header(name, value) } }
                .build()
            downloadClient.newCall(request).execute().use { response ->
                if (response.code !in 200..299) return@use false
                val type = response.header("Content-Type").orEmpty().lowercase()
                if ("mpegurl" in type || "vnd.apple.mpegurl" in type) return@use false
                val head = response.body?.byteStream()?.readNBytes(32) ?: return@use false
                if (head.startsWith("#EXTM3U".toByteArray())) return@use false
                when (format.codec?.lowercase()) {
                    "flac", "x-flac" -> head.startsWith("fLaC".toByteArray())
                    "m4a", "mp4", "alac" -> head.size >= 8 &&
                        head.copyOfRange(4, 8).contentEquals("ftyp".toByteArray())
                    else -> head.isNotEmpty()
                }
            }
        }.onFailure { Log.w(TAG, "could not probe source file: ${it.message}") }.getOrDefault(false)
    }

    private fun ByteArray.startsWith(prefix: ByteArray): Boolean =
        size >= prefix.size && prefix.indices.all { this[it] == prefix[it] }

    private fun open(url: String, position: Long, length: Long) = downloadClient
        .newCall(
            Request.Builder()
                .url(url)
                .header("Range", "bytes=$position-${position + length - 1}")
                .apply {
                    StreamResolver.mediaHeadersFor(url)
                        .forEach { (name, value) -> header(name, value) }
                }
                .build(),
        )
        .execute()

    /**
     * How many bytes the whole track is.
     *
     * Every progressive googlevideo URL carries it as `clen`, which costs no
     * request at all. The `bytes=0-0` probe behind it is for the URLs that
     * don't — the extraction failsafe can produce one — and reads the total out
     * of the `Content-Range` header of a one-byte response.
     */
    private fun contentLength(url: String): Long? {
        url.toHttpUrlOrNull()?.queryParameter("clen")?.toLongOrNull()
            ?.takeIf { it > 0 }
            ?.let { return it }

        return runCatching {
            open(url, 0, 1).use { response ->
                response.header("Content-Range")
                    ?.substringAfter('/', "")
                    ?.toLongOrNull()
                    ?.takeIf { it > 0 }
            }
        }.onFailure { Log.w(TAG, "could not measure the track: ${it.message}") }.getOrNull()
    }

    private val REFUSAL_CODES = setOf(403, 404, 410)

    /**
     * Start offset of a `Content-Range: bytes <start>-<end>/<total>`
     * header, or null when absent/malformed/the star-range form (the 416
     * form, which names no start).
     */
    private fun contentRangeStart(header: String?): Long? {
        val value = header?.trim()?.lowercase(Locale.ROOT) ?: return null
        if (!value.startsWith("bytes ")) return null
        val range = value.removePrefix("bytes ").substringBefore('/').trim()
        return range.substringBefore('-').trim().toLongOrNull()
    }
}
