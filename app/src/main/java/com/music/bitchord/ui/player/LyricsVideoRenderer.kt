package com.music.bitchord.ui.player

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.opengl.GLUtils
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.view.Surface
import com.music.bitchord.data.model.Song
import com.music.bitchord.download.DownloadFormatResolver
import com.music.bitchord.download.Downloads
import com.music.bitchord.ui.replay.Fonts
import com.music.bitchord.ui.replay.drawArtwork
import com.music.bitchord.ui.replay.drawBackdrop
import com.music.bitchord.ui.replay.loadBitmap
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Synced lyrics video: selected lines over the exact audio slice, rendered
 * with MediaCodec (H.264 surface input + AAC) into an MP4. No new dependency.
 * Audio comes from the local/downloaded file when present, else the best
 * direct stream the download resolver can name is fetched to a temp file.
 * If no audio can be obtained the render fails honestly — never silent.
 */
internal object LyricsVideoRenderer {
    const val WIDTH = 1080
    const val HEIGHT = 1920
    private const val FPS = 30
    private const val MAX_AUDIO_BYTES = 90L * 1024 * 1024

    class NoAudioException(message: String) : Exception(message)

    data class Result(val file: File, val plan: LyricsVideoPlan.Plan)

    suspend fun render(
        context: Context,
        request: LyricsShareRequest,
        theme: LyricsVideoTheme,
        onProgress: (Float) -> Unit,
    ): Result = withContext(Dispatchers.Default) {
        val plan = LyricsVideoPlan.plan(request.lines)
        require(plan.durationMs > 0) { "no lines" }
        onProgress(0.02f)
        val audioFile = obtainAudio(context, request.song) { p ->
            onProgress(0.02f + p * 0.23f)
        }
        val tempAudio = audioFile.second
        try {
            val pcm = decodeSlice(context, audioFile.first, plan)
            onProgress(0.35f)
            val cover = request.artworkUrl?.let { loadBitmap(context, it) }
            val dir = File(context.cacheDir, "shared_lyrics").apply { mkdirs() }
            val out = File(dir, "umtify_lyrics_video.mp4")
            encode(context, request, theme, plan, cover, pcm, out) { p ->
                onProgress(0.35f + p * 0.65f)
            }
            Result(out, plan)
        } finally {
            tempAudio?.delete()
        }
    }

    // ── Audio acquisition ────────────────────────────────────────────────

    /** Returns the audio source (Uri or File path) and a temp file to delete. */
    private suspend fun obtainAudio(
        context: Context,
        song: Song,
        onProgress: (Float) -> Unit,
    ): Pair<String, File?> {
        song.localUri?.takeIf { it.isNotBlank() }?.let { return it to null }
        val downloaded = runCatching { Downloads.getDownloadedSongs(context) }
            .getOrDefault(emptyList())
            .firstOrNull {
                it.localUri != null &&
                    (it.videoId == song.videoId ||
                        (it.title.equals(song.title, true) &&
                            it.artist.equals(song.artist, true)))
            }
        downloaded?.localUri?.let { return it to null }
        val options = runCatching { DownloadFormatResolver.resolveFormats(song) }
            .getOrDefault(emptyList())
            .filter { it.streamUrl.startsWith("http") }
            .sortedBy { option ->
                when {
                    option.codec.contains("aac", true) ||
                        option.fileExtension.equals("m4a", true) -> 0
                    option.codec.contains("mp3", true) -> 1
                    option.codec.contains("opus", true) -> 2
                    option.isLossless -> 3
                    else -> 4
                }
            }
        val option = options.firstOrNull()
            ?: throw NoAudioException("no audio source")
        val temp = File(context.cacheDir, "lyrics_video_audio.${option.fileExtension}")
        download(option.streamUrl, option.headers, temp, onProgress)
        return temp.absolutePath to temp
    }

    private suspend fun download(
        url: String,
        headers: Map<String, String>,
        dest: File,
        onProgress: (Float) -> Unit,
    ) {
        withContext(Dispatchers.IO) {
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
            conn.inputStream.use { input ->
                val total = conn.contentLengthLong
                var read = 0L
                FileOutputStream(dest).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        read += n
                        if (read > MAX_AUDIO_BYTES) {
                            throw NoAudioException("audio too large")
                        }
                        output.write(buffer, 0, n)
                        if (total > 0) onProgress(read.toFloat() / total)
                    }
                }
            }
        }
    }

    // ── Audio decode + trim ──────────────────────────────────────────────

    private class Pcm(val data: ByteArray, val sampleRate: Int, val channels: Int)

    private suspend fun decodeSlice(
        context: Context,
        source: String,
        plan: LyricsVideoPlan.Plan,
    ): Pcm {
        val extractor = MediaExtractor()
        try {
            if (source.startsWith("content://") || source.startsWith("file://")) {
                extractor.setDataSource(context, Uri.parse(source), null)
            } else {
                extractor.setDataSource(source)
            }
            var track = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                    track = i
                    format = f
                    break
                }
            }
            val inputFormat = format ?: throw NoAudioException("no audio track")
            extractor.selectTrack(track)
            val mime = inputFormat.getString(MediaFormat.KEY_MIME)!!
            val decoder = MediaCodec.createDecoderByType(mime)
            try {
                decoder.configure(inputFormat, null, null, 0)
                decoder.start()
                extractor.seekTo(plan.windowStartMs * 1000, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                val chunks = mutableListOf<ByteArray>()
                var sampleRate = inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                var channels = inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                val info = MediaCodec.BufferInfo()
                var inputDone = false
                var outputDone = false
                while (!outputDone) {
                    currentCoroutineContext().ensureActive()
                    if (!inputDone) {
                        val inIndex = decoder.dequeueInputBuffer(10_000)
                        if (inIndex >= 0) {
                            val buffer = decoder.getInputBuffer(inIndex)!!
                            val size = extractor.readSampleData(buffer, 0)
                            if (size < 0 || extractor.sampleTime > plan.windowEndMs * 1000 + 2_000_000) {
                                decoder.queueInputBuffer(
                                    inIndex, 0, 0, 0,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                                )
                                inputDone = true
                            } else {
                                decoder.queueInputBuffer(
                                    inIndex, 0, size, extractor.sampleTime, 0,
                                )
                                extractor.advance()
                            }
                        }
                    }
                    var outIndex = decoder.dequeueOutputBuffer(info, 10_000)
                    while (outIndex >= 0) {
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                            outputDone = true
                        }
                        val buffer = decoder.getOutputBuffer(outIndex)
                        if (buffer != null && info.size > 0) {
                            val ptsMs = info.presentationTimeUs / 1000
                            if (ptsMs + 100 >= plan.windowStartMs &&
                                ptsMs <= plan.windowEndMs
                            ) {
                                val bytes = ByteArray(info.size)
                                buffer.position(info.offset)
                                buffer.limit(info.offset + info.size)
                                buffer.get(bytes)
                                chunks += bytes
                            }
                        }
                        decoder.releaseOutputBuffer(outIndex, false)
                        outIndex = decoder.dequeueOutputBuffer(info, 0)
                    }
                    if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        val out = decoder.outputFormat
                        sampleRate = out.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        channels = out.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    }
                }
                val total = chunks.sumOf { it.size }
                if (total == 0) throw NoAudioException("empty audio slice")
                val data = ByteArray(total)
                var pos = 0
                for (chunk in chunks) {
                    chunk.copyInto(data, pos)
                    pos += chunk.size
                }
                applyFades(data, sampleRate, channels)
                // Trim/pad to the exact plan length.
                val frameBytes = channels * 2
                val wanted = (plan.durationMs * sampleRate / 1000).toInt() * frameBytes
                val exact = when {
                    data.size > wanted -> data.copyOf(wanted)
                    data.size < wanted -> data + ByteArray(wanted - data.size)
                    else -> data
                }
                return Pcm(exact, sampleRate, channels.coerceIn(1, 2))
            } finally {
                runCatching { decoder.stop() }
                decoder.release()
            }
        } finally {
            extractor.release()
        }
    }

    private fun applyFades(data: ByteArray, sampleRate: Int, channels: Int) {
        val fadeFrames = sampleRate * 180 / 1000
        val frames = data.size / (channels * 2)
        val buffer = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until min(fadeFrames, frames)) {
            val gainIn = i.toFloat() / fadeFrames
            val gainOut = gainIn
            for (ch in 0 until channels) {
                val inPos = (i * channels + ch) * 2
                buffer.putShort(inPos, (buffer.getShort(inPos) * gainIn).roundToInt().toShort())
                val outFrame = frames - 1 - i
                if (outFrame > i) {
                    val outPos = (outFrame * channels + ch) * 2
                    buffer.putShort(outPos, (buffer.getShort(outPos) * gainOut).roundToInt().toShort())
                }
            }
        }
    }

    // ── Encode ───────────────────────────────────────────────────────────

    private suspend fun encode(
        context: Context,
        request: LyricsShareRequest,
        theme: LyricsVideoTheme,
        plan: LyricsVideoPlan.Plan,
        cover: Bitmap?,
        pcm: Pcm,
        out: File,
        onProgress: (Float) -> Unit,
    ) {
        val videoFormat = MediaFormat.createVideoFormat(
            MediaFormat.MIMETYPE_VIDEO_AVC, WIDTH, HEIGHT,
        ).apply {
            setInteger(
                MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface,
            )
            setInteger(MediaFormat.KEY_BIT_RATE, 8_000_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, FPS)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
        }
        val audioFormat = MediaFormat.createAudioFormat(
            MediaFormat.MIMETYPE_AUDIO_AAC, pcm.sampleRate, pcm.channels,
        ).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 192_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 64 * 1024)
        }
        val videoEncoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        val audioEncoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        val muxer = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var surface: Surface? = null
        var egl: EglSurface? = null
        try {
            videoEncoder.configure(videoFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            surface = videoEncoder.createInputSurface()
            videoEncoder.start()
            audioEncoder.configure(audioFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            audioEncoder.start()
            egl = EglSurface(surface)
            val painter = FramePainter(context, request, theme, plan, cover)

            var videoTrack = -1
            var audioTrack = -1
            var muxerStarted = false
            val info = MediaCodec.BufferInfo()
            fun drain(encoder: MediaCodec, isVideo: Boolean, endOfStream: Boolean) {
                while (true) {
                    val index = encoder.dequeueOutputBuffer(info, if (endOfStream) 10_000 else 0)
                    when {
                        index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val track = muxer.addTrack(encoder.outputFormat)
                            if (isVideo) videoTrack = track else audioTrack = track
                            if (videoTrack >= 0 && audioTrack >= 0 && !muxerStarted) {
                                muxer.start()
                                muxerStarted = true
                            }
                        }
                        index >= 0 -> {
                            val buffer = encoder.getOutputBuffer(index)
                            if (buffer != null && info.size > 0 &&
                                info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 &&
                                muxerStarted
                            ) {
                                buffer.position(info.offset)
                                buffer.limit(info.offset + info.size)
                                muxer.writeSampleData(
                                    if (isVideo) videoTrack else audioTrack, buffer, info,
                                )
                            }
                            val done = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                            encoder.releaseOutputBuffer(index, false)
                            if (done) return
                        }
                        else -> return
                    }
                }
            }

            // Feed audio in ~0.5s chunks interleaved with frames by time.
            val audioChunkBytes = pcm.sampleRate * pcm.channels * 2 / 2
            var audioPos = 0
            var audioPtsUs = 0L
            var audioDone = false
            fun feedAudio(untilMs: Long) {
                while (!audioDone && audioPtsUs / 1000 <= untilMs) {
                    val index = audioEncoder.dequeueInputBuffer(10_000)
                    if (index < 0) return
                    val buffer = audioEncoder.getInputBuffer(index)!!
                    buffer.clear()
                    val remaining = pcm.data.size - audioPos
                    if (remaining <= 0) {
                        audioEncoder.queueInputBuffer(
                            index, 0, 0, audioPtsUs,
                            MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                        )
                        audioDone = true
                    } else {
                        val n = min(audioChunkBytes, min(remaining, buffer.remaining()))
                        buffer.put(pcm.data, audioPos, n)
                        audioEncoder.queueInputBuffer(index, 0, n, audioPtsUs, 0)
                        audioPos += n
                        audioPtsUs += n * 1_000_000L / (pcm.sampleRate * pcm.channels * 2)
                    }
                }
            }

            val frameCount = (plan.durationMs * FPS / 1000).toInt().coerceAtLeast(1)
            for (frame in 0 until frameCount) {
                currentCoroutineContext().ensureActive()
                val tMs = frame * 1000L / FPS
                val bitmap = painter.draw(plan.windowStartMs + tMs, tMs.toFloat() / plan.durationMs)
                egl.drawBitmap(bitmap)
                egl.setPresentationTime(tMs * 1_000_000L)
                egl.swap()
                feedAudio(tMs)
                drain(videoEncoder, true, false)
                drain(audioEncoder, false, false)
                if (frame % 15 == 0) onProgress(frame.toFloat() / frameCount)
            }
            feedAudio(Long.MAX_VALUE)
            videoEncoder.signalEndOfInputStream()
            drain(videoEncoder, true, true)
            drain(audioEncoder, false, true)
            onProgress(1f)
            if (!muxerStarted) throw NoAudioException("encoder produced no tracks")
        } catch (e: CancellationException) {
            out.delete()
            throw e
        } finally {
            egl?.release()
            runCatching { videoEncoder.stop() }
            videoEncoder.release()
            runCatching { audioEncoder.stop() }
            audioEncoder.release()
            surface?.release()
            runCatching { muxer.stop() }
            muxer.release()
        }
    }

    // ── Frame painting ───────────────────────────────────────────────────

    /**
     * Paints one 1080x1920 frame: the theme's procedural background, the
     * header and UMtify footer baked into a backdrop, then the passage in a
     * focus layout — the sung line large and centred, its neighbours smaller
     * and dimmer, the whole block scrolling smoothly as lines advance.
     * Lines wrap in full; nothing is ever ellipsised.
     */
    private class FramePainter(
        context: Context,
        private val request: LyricsShareRequest,
        private val theme: LyricsVideoTheme,
        private val plan: LyricsVideoPlan.Plan,
        cover: Bitmap?,
    ) {
        private val type = Fonts(context)
        private val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        private val canvas = Canvas(bitmap)
        private val backdrop = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        private val accent = theme.accent.toInt()
        private val secondary = theme.secondary.toInt()
        private val textColor = theme.text.toInt()

        /** One line laid out: wrapped rows, sub rows, and its place in the block. */
        private class Block(
            val timed: LyricsVideoPlan.TimedLine,
            val rows: List<LyricsVideoLayout.WrappedRow>,
            val subRows: List<String>,
            val top: Float,
            val height: Float,
        ) {
            val center: Float get() = top + height / 2f
        }

        private val activeSize: Float
        private val subSize: Float
        private val blocks: List<Block>

        init {
            val longest = plan.lines.maxOfOrNull { it.line.text.length } ?: 0
            activeSize = LyricsVideoLayout.activeFontSize(longest, plan.lines.size)
            subSize = activeSize * 0.5f
            val measurePaint = type.heading(activeSize, textColor).apply {
                letterSpacing = theme.letterSpacing
            }
            val subPaint = type.body(subSize, textColor)
            // Wrap inside a reserve so the active line's focus scale still
            // fits the frame: rows are laid out once, then scaled to focus.
            val wrapWidth = CONTENT_W / FOCUS_SCALE
            var cursor = 0f
            blocks = plan.lines.map { timed ->
                val rows = LyricsVideoLayout.wrap(timed.line.text, wrapWidth) {
                    measurePaint.measureText(it)
                }
                val sub = timed.line.subText?.takeIf { it.isNotBlank() }
                val subRows = if (sub == null) {
                    emptyList()
                } else {
                    LyricsVideoLayout.wrap(sub, CONTENT_W / FOCUS_SCALE) { subPaint.measureText(it) }
                        .map { it.text }
                }
                val height = rows.size * activeSize * ROW_LEAD +
                    if (subRows.isEmpty()) {
                        0f
                    } else {
                        activeSize * 0.16f + subRows.size * subSize * SUB_LEAD
                    }
                Block(timed, rows, subRows, cursor, height).also {
                    cursor += height + activeSize * BLOCK_GAP
                }
            }
            paintBackdrop(cover)
        }

        private fun paintBackdrop(cover: Bitmap?) {
            val bg = Canvas(backdrop)
            if (theme.decoration == LyricsVideoDecoration.COVER_BLUR && cover != null) {
                drawBackdrop(bg, cover, 0f, HEIGHT.toFloat())
                bg.drawRect(
                    0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat(),
                    Paint().apply { color = Color.argb(120, 6, 8, 14) },
                )
            } else {
                bg.drawRect(
                    0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat(),
                    Paint().apply {
                        shader = LinearGradient(
                            0f, 0f, WIDTH * 0.35f, HEIGHT.toFloat(),
                            theme.top.toInt(), theme.bottom.toInt(),
                            Shader.TileMode.CLAMP,
                        )
                    },
                )
                // A cover-derived wash even on procedural themes, kept faint
                // so the theme palette stays in charge.
                if (theme.decoration == LyricsVideoDecoration.COVER_BLUR) {
                    glow(bg, WIDTH / 2f, HEIGHT * 0.34f, WIDTH * 0.8f, theme.glow.toInt(), 90)
                }
            }
            if (theme.glassPanel) {
                val panel = RectF(56f, VIEWPORT_TOP - 56f, WIDTH - 56f, VIEWPORT_BOTTOM + 56f)
                bg.drawRoundRect(
                    panel, 60f, 60f,
                    Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = Color.argb(110, 10, 14, 24)
                    },
                )
                bg.drawRoundRect(
                    panel, 60f, 60f,
                    Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        style = Paint.Style.STROKE
                        strokeWidth = 3f
                        shader = LinearGradient(
                            panel.left, panel.top, panel.left, panel.bottom,
                            withAlpha(accent, 150), withAlpha(accent, 30),
                            Shader.TileMode.CLAMP,
                        )
                    },
                )
            }
            paintHeader(bg, cover)
            paintFooter(bg)
        }

        /** Cover, then title and artist wrapped and shrunk — never cut. */
        private fun paintHeader(bg: Canvas, cover: Bitmap?) {
            val artX = MARGIN
            val artY = 132f
            val artSize = 148f
            drawArtwork(bg, cover, request.song.title, artX, artY, artSize, false)
            val textX = artX + artSize + 32f
            val textW = WIDTH - MARGIN - textX
            var y = artY + 6f
            y += drawWrappedBlock(
                bg, request.song.title, textX, y, textW,
                sizes = floatArrayOf(54f, 48f, 42f, 36f, 32f),
                maxRows = 2, heading = true, color = textColor,
            )
            y += 10f
            drawWrappedBlock(
                bg, request.song.artist, textX, y, textW,
                sizes = floatArrayOf(38f, 34f, 30f, 27f),
                maxRows = 2, heading = false, color = withAlpha(textColor, 205),
            )
            // Accent rule under the header, the theme's signature line.
            val rule = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    MARGIN, 0f, WIDTH - MARGIN, 0f,
                    accent, Color.TRANSPARENT, Shader.TileMode.CLAMP,
                )
            }
            bg.drawRoundRect(
                RectF(MARGIN, HEADER_RULE_Y, WIDTH - MARGIN, HEADER_RULE_Y + 5f),
                2.5f, 2.5f, rule,
            )
        }

        /**
         * Draws [text] wrapped at the largest size in [sizes] that fits
         * [maxRows]; at the smallest size it wraps to however many rows it
         * needs. Returns the height consumed.
         */
        private fun drawWrappedBlock(
            bg: Canvas,
            text: String,
            x: Float,
            top: Float,
            width: Float,
            sizes: FloatArray,
            maxRows: Int,
            heading: Boolean,
            color: Int,
        ): Float {
            var chosenSize = sizes.last()
            var rows: List<LyricsVideoLayout.WrappedRow> = emptyList()
            for (size in sizes) {
                val paint = if (heading) type.heading(size, color) else type.body(size, color)
                rows = LyricsVideoLayout.wrap(text, width) { paint.measureText(it) }
                chosenSize = size
                if (rows.size <= maxRows) break
            }
            val paint = if (heading) {
                type.heading(chosenSize, color)
            } else {
                type.body(chosenSize, color)
            }
            val lead = chosenSize * 1.18f
            rows.forEachIndexed { index, row ->
                bg.drawText(row.text, x, top + chosenSize + index * lead, paint)
            }
            return chosenSize + (rows.size - 1).coerceAtLeast(0) * lead
        }

        private fun paintFooter(bg: Canvas) {
            // Progress track; the fill is drawn per frame.
            bg.drawRoundRect(
                RectF(MARGIN, PROGRESS_Y, WIDTH - MARGIN, PROGRESS_Y + 8f),
                4f, 4f,
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = withAlpha(textColor, 55)
                },
            )
            // UMtify branding on every theme: accent dot, letterspaced word.
            val brand = type.heading(38f, textColor).apply { letterSpacing = 0.14f }
            val brandText = "UMtify"
            val brandW = brand.measureText(brandText)
            val dotR = 9f
            val startX = (WIDTH - brandW - dotR * 2 - 18f) / 2f
            val baseline = HEIGHT - 118f
            bg.drawCircle(
                startX + dotR, baseline - 13f, dotR,
                Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent },
            )
            bg.drawText(brandText, startX + dotR * 2 + 18f, baseline, brand)
        }

        fun draw(positionMs: Long, fraction: Float): Bitmap {
            canvas.drawBitmap(backdrop, 0f, 0f, null)
            val elapsedMs = (fraction * plan.durationMs).toLong()
            drawDecoration(elapsedMs)
            drawPassage(positionMs)
            // Progress fill.
            val fillW = (WIDTH - MARGIN * 2) * fraction.coerceIn(0f, 1f)
            if (fillW > 0f) {
                canvas.drawRoundRect(
                    RectF(MARGIN, PROGRESS_Y, MARGIN + fillW, PROGRESS_Y + 8f),
                    4f, 4f,
                    Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent },
                )
            }
            return bitmap
        }

        private fun drawPassage(positionMs: Long) {
            if (blocks.isEmpty()) return
            val active = LyricsVideoPlan.activeIndex(plan, positionMs)
                .coerceIn(0, blocks.lastIndex)
            val progress = LyricsVideoPlan.lineProgress(blocks[active].timed, positionMs)
            // Smooth scroll: hold the sung line centred, then ease to the
            // next line's centre over the last quarter of its time.
            val next = (active + 1).coerceAtMost(blocks.lastIndex)
            val ease = smoothStep(((progress - 0.72f) / 0.28f).coerceIn(0f, 1f))
            val focusCenter = blocks[active].center +
                (blocks[next].center - blocks[active].center) * ease
            val focusIndex = active + ease
            val offsetY = VIEWPORT_CENTER - focusCenter

            canvas.save()
            canvas.clipRect(0f, VIEWPORT_TOP, WIDTH.toFloat(), VIEWPORT_BOTTOM)
            blocks.forEachIndexed { index, block ->
                val blockCenterY = block.center + offsetY
                if (blockCenterY < VIEWPORT_TOP - block.height ||
                    blockCenterY > VIEWPORT_BOTTOM + block.height
                ) {
                    return@forEachIndexed
                }
                val distance = kotlin.math.abs(index - focusIndex)
                val scale = (FOCUS_SCALE - distance * 0.20f).coerceIn(0.84f, FOCUS_SCALE)
                val baseAlpha = when {
                    distance < 0.5f -> 255
                    distance < 1.5f -> 155
                    distance < 2.5f -> 100
                    else -> 58
                }
                // Fade toward the viewport edges so scrolling lines melt out
                // instead of being sliced by the clip.
                val edge = kotlin.math.abs(blockCenterY - VIEWPORT_CENTER) /
                    ((VIEWPORT_BOTTOM - VIEWPORT_TOP) / 2f)
                val alpha = (baseAlpha * (1f - 0.45f * edge * edge)).toInt()
                    .coerceIn(0, 255)
                drawBlock(block, block.top + offsetY, scale, alpha, index == active, progress)
            }
            canvas.restore()
        }

        private fun drawBlock(
            block: Block,
            top: Float,
            scale: Float,
            alpha: Int,
            isActive: Boolean,
            progress: Float,
        ) {
            val centerX = if (theme.leftAligned) MARGIN else WIDTH / 2f
            val centerY = top + block.height / 2f
            canvas.save()
            canvas.translate(centerX, centerY)
            canvas.scale(scale, scale)
            canvas.translate(-centerX, -centerY)
            val paint = type.heading(activeSize, withAlpha(textColor, alpha)).apply {
                letterSpacing = theme.letterSpacing
            }
            var y = top + activeSize
            val sungChars = progress * block.timed.line.text.trim().length
            block.rows.forEach { row ->
                val x = if (theme.leftAligned) {
                    MARGIN
                } else {
                    (WIDTH - paint.measureText(row.text)) / 2f
                }
                canvas.drawText(row.text, x, y, paint)
                if (isActive) {
                    // Karaoke sweep in the accent colour, mapped onto this
                    // wrapped row by character offset so every row sweeps.
                    val rowSung = ((sungChars - row.startChar) / row.text.length)
                        .coerceIn(0f, 1f)
                    if (rowSung > 0f) {
                        val sweep = type.heading(activeSize, accent).apply {
                            letterSpacing = theme.letterSpacing
                        }
                        canvas.save()
                        canvas.clipRect(
                            x, y - activeSize * 1.25f,
                            x + paint.measureText(row.text) * rowSung,
                            y + activeSize * 0.4f,
                        )
                        canvas.drawText(row.text, x, y, sweep)
                        canvas.restore()
                    }
                }
                y += activeSize * ROW_LEAD
            }
            if (block.subRows.isNotEmpty()) {
                val subPaint = type.body(subSize, withAlpha(textColor, alpha * 3 / 4))
                var subY = top + block.rows.size * activeSize * ROW_LEAD +
                    activeSize * 0.16f + subSize
                block.subRows.forEach { row ->
                    val x = if (theme.leftAligned) {
                        MARGIN
                    } else {
                        (WIDTH - subPaint.measureText(row)) / 2f
                    }
                    canvas.drawText(row, x, subY, subPaint)
                    subY += subSize * SUB_LEAD
                }
            }
            canvas.restore()
        }

        // ── Theme decoration, animated by elapsed time ───────────────────

        private fun drawDecoration(elapsedMs: Long) {
            val t = elapsedMs / 1000f
            val drift = sin(t * 0.55f)
            // Every theme breathes: a slow glow drifting behind the passage.
            glow(
                canvas,
                WIDTH / 2f + drift * 170f,
                HEIGHT * (0.36f + 0.05f * sin(t * 0.4f)),
                WIDTH * 0.78f, theme.glow.toInt(), 64,
            )
            canvas.save()
            canvas.clipRect(0f, 0f, WIDTH.toFloat(), PROGRESS_Y - 24f)
            when (theme.decoration) {
                LyricsVideoDecoration.COVER_BLUR -> Unit // the cover is the art
                LyricsVideoDecoration.GLASS_PANEL -> {
                    glow(canvas, WIDTH * 0.18f, HEIGHT * 0.22f, 340f, secondary, 52)
                    glow(canvas, WIDTH * 0.86f, HEIGHT * 0.72f, 380f, accent, 44)
                }
                LyricsVideoDecoration.MINIMAL_RULES -> {
                    val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = withAlpha(textColor, 34)
                    }
                    for (row in 0..5) {
                        for (col in 0..7) {
                            canvas.drawCircle(
                                120f + col * 120f, 560f + row * 170f, 3.5f, dot,
                            )
                        }
                    }
                    canvas.drawRect(
                        MARGIN, VIEWPORT_BOTTOM + 36f, MARGIN + 72f, VIEWPORT_BOTTOM + 41f,
                        Paint().apply { color = accent },
                    )
                }
                LyricsVideoDecoration.AURORA_RIBBONS -> {
                    for (band in 0..2) {
                        val path = Path()
                        val baseY = 430f + band * 150f
                        path.moveTo(-60f, baseY)
                        var x = -60f
                        while (x <= WIDTH + 60f) {
                            val y = baseY + sin(x / 240f + t * 0.7f + band * 1.7f) * 90f
                            path.lineTo(x, y)
                            x += 36f
                        }
                        path.lineTo(WIDTH + 60f, baseY + 260f)
                        path.lineTo(-60f, baseY + 260f)
                        path.close()
                        canvas.drawPath(
                            path,
                            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                color = withAlpha(
                                    if (band == 1) secondary else accent,
                                    30 - band * 7,
                                )
                            },
                        )
                    }
                }
                LyricsVideoDecoration.NEON_GRID -> {
                    val horizon = VIEWPORT_BOTTOM + 30f
                    val pulse = 0.75f + 0.25f * sin(t * 2.4f)
                    val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        style = Paint.Style.STROKE
                        strokeWidth = 2.5f
                        color = withAlpha(accent, (120 * pulse).toInt())
                    }
                    canvas.drawLine(0f, horizon, WIDTH.toFloat(), horizon, line)
                    for (i in -6..6) {
                        canvas.drawLine(
                            WIDTH / 2f + i * 46f, horizon,
                            WIDTH / 2f + i * 210f, HEIGHT.toFloat(), line,
                        )
                    }
                    for (i in 1..5) {
                        val y = horizon + i * i * 13f
                        canvas.drawLine(0f, y, WIDTH.toFloat(), y, line)
                    }
                    glow(canvas, WIDTH / 2f, 430f, 420f, secondary, 56)
                }
                LyricsVideoDecoration.SUNSET_SUN -> {
                    val sunY = 520f + sin(t * 0.3f) * 14f
                    glow(canvas, WIDTH / 2f, sunY, 560f, accent, 110)
                    canvas.drawCircle(
                        WIDTH / 2f, sunY, 215f,
                        Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            shader = LinearGradient(
                                0f, sunY - 215f, 0f, sunY + 215f,
                                accent, secondary, Shader.TileMode.CLAMP,
                            )
                        },
                    )
                    // Retro horizon bands slicing the sun's lower half.
                    val bandPaint = Paint().apply { color = withAlpha(theme.bottom.toInt(), 200) }
                    for (i in 0..3) {
                        val y = sunY + 60f + i * 44f
                        canvas.drawRect(0f, y, WIDTH.toFloat(), y + 10f + i * 5f, bandPaint)
                    }
                }
                LyricsVideoDecoration.OCEAN_WAVES -> {
                    for (layer in 0..2) {
                        val path = Path()
                        val baseY = VIEWPORT_BOTTOM - 60f + layer * 74f
                        path.moveTo(0f, HEIGHT.toFloat())
                        path.lineTo(0f, baseY)
                        var x = 0f
                        while (x <= WIDTH) {
                            val y = baseY + sin(x / 170f + t * (0.8f + layer * 0.35f)) * 34f
                            path.lineTo(x, y)
                            x += 30f
                        }
                        path.lineTo(WIDTH.toFloat(), HEIGHT.toFloat())
                        path.close()
                        canvas.drawPath(
                            path,
                            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                color = withAlpha(
                                    if (layer == 0) accent else secondary,
                                    34 + layer * 22,
                                )
                            },
                        )
                    }
                    glow(canvas, WIDTH * 0.8f, 420f, 360f, accent, 48)
                }
                LyricsVideoDecoration.ROSE_PETALS -> {
                    val petal = Paint(Paint.ANTI_ALIAS_FLAG)
                    for (i in 0 until 16) {
                        val seedX = ((i * 271) % 980 + 50).toFloat()
                        val fall = ((i * 389) % 1500 + t * (26f + i % 5 * 7f)) % 1650f
                        val x = seedX + sin(t * 0.9f + i * 1.3f) * 36f
                        val y = 240f + fall
                        petal.color = withAlpha(if (i % 2 == 0) accent else secondary, 66)
                        canvas.save()
                        canvas.translate(x, y)
                        canvas.rotate(sin(t + i) * 40f + i * 23f)
                        canvas.drawOval(RectF(-26f, -13f, 26f, 13f), petal)
                        canvas.restore()
                    }
                    glow(canvas, WIDTH / 2f, HEIGHT * 0.4f, WIDTH * 0.66f, theme.glow.toInt(), 72)
                }
                LyricsVideoDecoration.EDITORIAL_RULES -> {
                    val rule = Paint().apply { color = withAlpha(textColor, 46) }
                    canvas.drawRect(MARGIN, 470f, WIDTH - MARGIN, 472f, rule)
                    canvas.drawRect(MARGIN, VIEWPORT_BOTTOM + 44f, WIDTH - MARGIN, VIEWPORT_BOTTOM + 46f, rule)
                    canvas.drawRect(
                        MARGIN, 470f, MARGIN + 4f, VIEWPORT_BOTTOM + 44f,
                        Paint().apply { color = withAlpha(accent, 170) },
                    )
                    val index = type.heading(150f, withAlpha(textColor, 26))
                    val indexText = "01"
                    canvas.drawText(
                        indexText,
                        WIDTH - MARGIN - index.measureText(indexText),
                        640f, index,
                    )
                }
                LyricsVideoDecoration.STARFIELD -> {
                    val star = Paint(Paint.ANTI_ALIAS_FLAG)
                    for (i in 0 until 130) {
                        val x = ((i * 337 + 91) % WIDTH).toFloat()
                        val y = ((i * 521 + 47) % 1620).toFloat()
                        val twinkle = 0.45f + 0.55f *
                            (0.5f + 0.5f * sin(t * (1.2f + i % 7 * 0.31f) + i * 2.1f))
                        star.color = withAlpha(
                            if (i % 9 == 0) secondary else textColor,
                            (200 * twinkle).toInt(),
                        )
                        canvas.drawCircle(x, y, if (i % 11 == 0) 3.4f else 2f, star)
                    }
                    glow(canvas, WIDTH * 0.24f, HEIGHT * 0.3f, 460f, theme.glow.toInt(), 66)
                    glow(canvas, WIDTH * 0.82f, HEIGHT * 0.62f, 400f, secondary, 34)
                }
                LyricsVideoDecoration.MIST_LAYERS -> {
                    for (layer in 0..3) {
                        val y = 620f + layer * 260f + sin(t * 0.35f + layer * 1.9f) * 42f
                        val x = WIDTH / 2f + sin(t * 0.22f + layer * 2.4f) * 190f
                        glow(
                            canvas, x, y, 560f,
                            if (layer % 2 == 0) theme.glow.toInt() else accent,
                            40,
                        )
                    }
                }
                LyricsVideoDecoration.STAGE_BEAMS -> {
                    for (side in 0..1) {
                        val originX = if (side == 0) 90f else WIDTH - 90f
                        val sway = sin(t * 0.8f + side * 2.6f) * 190f
                        val targetX = WIDTH / 2f + sway + if (side == 0) -130f else 130f
                        val path = Path().apply {
                            moveTo(originX, 0f)
                            lineTo(targetX - 150f, VIEWPORT_BOTTOM + 60f)
                            lineTo(targetX + 150f, VIEWPORT_BOTTOM + 60f)
                            close()
                        }
                        canvas.drawPath(
                            path,
                            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                shader = LinearGradient(
                                    0f, 0f, 0f, VIEWPORT_BOTTOM,
                                    withAlpha(if (side == 0) accent else secondary, 58),
                                    Color.TRANSPARENT, Shader.TileMode.CLAMP,
                                )
                            },
                        )
                        glow(canvas, originX, 30f, 150f, accent, 90)
                    }
                }
            }
            canvas.restore()
        }

        private fun glow(canvas: Canvas, cx: Float, cy: Float, radius: Float, color: Int, alpha: Int) {
            canvas.drawPaint(
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = RadialGradient(
                        cx, cy, radius,
                        withAlpha(color, alpha), Color.TRANSPARENT,
                        Shader.TileMode.CLAMP,
                    )
                },
            )
        }

        private fun withAlpha(color: Int, alpha: Int): Int =
            Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))

        private fun smoothStep(x: Float): Float = x * x * (3f - 2f * x)

        private companion object {
            const val MARGIN = 112f
            const val CONTENT_W = WIDTH - MARGIN * 2
            const val HEADER_RULE_Y = 392f
            const val VIEWPORT_TOP = 500f
            const val VIEWPORT_BOTTOM = 1560f
            const val VIEWPORT_CENTER = (VIEWPORT_TOP + VIEWPORT_BOTTOM) / 2f
            const val PROGRESS_Y = 1648f
            const val FOCUS_SCALE = 1.14f
            const val ROW_LEAD = 1.24f
            const val SUB_LEAD = 1.28f
            const val BLOCK_GAP = 0.62f
        }
    }

    // ── Gallery save ─────────────────────────────────────────────────────

    suspend fun saveToGallery(context: Context, file: File, title: String): Boolean =
        withContext(Dispatchers.IO) {
            runCatching {
                val name = "UMtify_Lyrics_${title.replace(Regex("[^A-Za-z0-9 ]"), "").trim()}.mp4"
                val values = ContentValues().apply {
                    put(MediaStore.Video.Media.DISPLAY_NAME, name)
                    put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        put(
                            MediaStore.Video.Media.RELATIVE_PATH,
                            Environment.DIRECTORY_MOVIES + "/UMtify",
                        )
                        put(MediaStore.Video.Media.IS_PENDING, 1)
                    }
                }
                val uri = context.contentResolver.insert(
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values,
                ) ?: return@runCatching false
                context.contentResolver.openOutputStream(uri)?.use { output ->
                    file.inputStream().use { it.copyTo(output) }
                } ?: return@runCatching false
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    values.clear()
                    values.put(MediaStore.Video.Media.IS_PENDING, 0)
                    context.contentResolver.update(uri, values, null, null)
                }
                true
            }.getOrDefault(false)
        }
}

/** Minimal EGL surface that draws a Bitmap as a full-screen quad. */
private class EglSurface(surface: Surface) {
    private val display: EGLDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    private var context: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var program = 0
    private var texture = 0

    init {
        val version = IntArray(2)
        EGL14.eglInitialize(display, version, 0, version, 1)
        val configAttribs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            0x3142, 1, // EGL_RECORDABLE_ANDROID
            EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        EGL14.eglChooseConfig(display, configAttribs, 0, configs, 0, 1, numConfigs, 0)
        val config = configs[0]!!
        context = EGL14.eglCreateContext(
            display, config, EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0,
        )
        eglSurface = EGL14.eglCreateWindowSurface(
            display, config, surface, intArrayOf(EGL14.EGL_NONE), 0,
        )
        EGL14.eglMakeCurrent(display, eglSurface, eglSurface, context)
        program = buildProgram()
        val textures = IntArray(1)
        GLES20.glGenTextures(1, textures, 0)
        texture = textures[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glViewport(0, 0, LyricsVideoRenderer.WIDTH, LyricsVideoRenderer.HEIGHT)
    }

    private fun buildProgram(): Int {
        val vertex = """
            attribute vec4 aPosition;
            attribute vec2 aTexCoord;
            varying vec2 vTexCoord;
            void main() {
                gl_Position = aPosition;
                vTexCoord = aTexCoord;
            }
        """.trimIndent()
        val fragment = """
            precision mediump float;
            varying vec2 vTexCoord;
            uniform sampler2D uTexture;
            void main() {
                gl_FragColor = texture2D(uTexture, vTexCoord);
            }
        """.trimIndent()
        fun shader(type: Int, source: String): Int {
            val id = GLES20.glCreateShader(type)
            GLES20.glShaderSource(id, source)
            GLES20.glCompileShader(id)
            return id
        }
        val id = GLES20.glCreateProgram()
        GLES20.glAttachShader(id, shader(GLES20.GL_VERTEX_SHADER, vertex))
        GLES20.glAttachShader(id, shader(GLES20.GL_FRAGMENT_SHADER, fragment))
        GLES20.glLinkProgram(id)
        return id
    }

    fun drawBitmap(bitmap: Bitmap) {
        GLES20.glUseProgram(program)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
        // Flip Y: bitmap rows are top-down, GL texture space is bottom-up.
        val vertices = floatBuffer(
            floatArrayOf(-1f, -1f, 0f, 1f, 1f, -1f, 1f, 1f, -1f, 1f, 0f, 0f, 1f, 1f, 1f, 0f),
        )
        val position = GLES20.glGetAttribLocation(program, "aPosition")
        val texCoord = GLES20.glGetAttribLocation(program, "aTexCoord")
        vertices.position(0)
        GLES20.glEnableVertexAttribArray(position)
        GLES20.glVertexAttribPointer(position, 2, GLES20.GL_FLOAT, false, 16, vertices)
        vertices.position(2)
        GLES20.glEnableVertexAttribArray(texCoord)
        GLES20.glVertexAttribPointer(texCoord, 2, GLES20.GL_FLOAT, false, 16, vertices)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "uTexture"), 0)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(position)
        GLES20.glDisableVertexAttribArray(texCoord)
    }

    private fun floatBuffer(values: FloatArray): FloatBuffer =
        ByteBuffer.allocateDirect(values.size * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
                put(values)
                position(0)
            }

    fun setPresentationTime(nanos: Long) {
        android.opengl.EGLExt.eglPresentationTimeANDROID(display, eglSurface, nanos)
    }

    fun swap() {
        EGL14.eglSwapBuffers(display, eglSurface)
    }

    fun release() {
        if (display != EGL14.EGL_NO_DISPLAY) {
            EGL14.eglMakeCurrent(
                display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE,
                EGL14.EGL_NO_CONTEXT,
            )
            EGL14.eglDestroySurface(display, eglSurface)
            EGL14.eglDestroyContext(display, context)
            EGL14.eglTerminate(display)
        }
    }
}
