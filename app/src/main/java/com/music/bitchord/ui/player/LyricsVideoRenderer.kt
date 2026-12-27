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
import android.graphics.Typeface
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
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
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
    private const val FPS = LyricsVideoFrameLayout.FPS
    private const val MAX_AUDIO_BYTES = 90L * 1024 * 1024

    class NoAudioException(message: String) : Exception(message)

    data class Result(val file: File, val plan: LyricsVideoPlan.Plan)

    suspend fun render(
        context: Context,
        request: LyricsShareRequest,
        theme: LyricsVideoTheme,
        style: LyricsVideoStyle = LyricsVideoStyle.DEFAULT,
        onProgress: (Float) -> Unit,
    ): Result = withContext(Dispatchers.Default) {
        val plan = LyricsVideoPlan.plan(request.lines)
        require(plan.durationMs > 0) { "no lines" }
        onProgress(0.02f)
        // The cover loads beside the audio work instead of after it: on a
        // slow network the sleeve no longer queues behind the download and
        // decode it has nothing to do with.
        coroutineScope {
            val coverDeferred = async(Dispatchers.IO) {
                request.artworkUrl?.let { loadBitmap(context, it) }
            }
            val audioFile = obtainAudio(context, request.song) { p ->
                onProgress(0.02f + p * 0.23f)
            }
            val tempAudio = audioFile.second
            try {
                val pcm = decodeSlice(context, audioFile.first, plan)
                onProgress(0.35f)
                val cover = coverDeferred.await()
                val dir = File(context.cacheDir, "shared_lyrics").apply { mkdirs() }
                val out = File(dir, "umtify_lyrics_video.mp4")
                encode(context, request, theme, style, plan, cover, pcm, out) { p ->
                    onProgress(0.35f + p * 0.65f)
                }
                Result(out, plan)
            } finally {
                tempAudio?.delete()
            }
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
        style: LyricsVideoStyle,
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
            // 24fps of mostly-still type needs less bitrate than 30 did;
            // VBR lets quiet passages spend almost nothing, a five-second
            // keyframe interval stops re-encoding the still backdrop, and
            // the lowest complexity setting is the encoder's fast path.
            setInteger(MediaFormat.KEY_BIT_RATE, 6_500_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, FPS)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 5)
            setInteger(MediaFormat.KEY_COMPLEXITY, 0)
            setInteger(
                MediaFormat.KEY_BITRATE_MODE,
                MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR,
            )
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
            val painter = FramePainter(context, request, theme, style, plan, cover)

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
                if (frame % 12 == 0) onProgress(frame.toFloat() / frameCount)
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
     * Paints one 1080x1920 frame. Everything that does not move — the
     * full-bleed cover wash or gradient mesh, the theme decoration, grain,
     * vignette, the large cover card, title, artist, accent rule, progress
     * track and brand — is baked once into [backdrop]. A frame then costs
     * one backdrop blit, the passage, and the progress fill, with paints,
     * rects, paths and text measurements all reused or cached: the hot loop
     * allocates nothing. The passage is a focus layout — the sung line large
     * and centred in its viewport, neighbours smaller and dimmer, the block
     * scrolling smoothly as lines advance. Lines wrap in full; nothing is
     * ever ellipsised.
     */
    private class FramePainter(
        context: Context,
        private val request: LyricsShareRequest,
        private val theme: LyricsVideoTheme,
        private val style: LyricsVideoStyle,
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
        private val bottomColor = theme.bottom.toInt()

        // Reused every frame; configured in place, never reallocated.
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val sweepPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val wordPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val subPaint = type.body(30f, textColor)
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.style = Paint.Style.STROKE
        }
        private val rect = RectF()
        private val path = Path()
        private val headingFace = type.heading(10f, textColor).typeface
        private val serifFace = Typeface.create(Typeface.SERIF, Typeface.BOLD_ITALIC)

        /** One word of a wrapped row, measured once for the multicolor sweep. */
        private class WordSpan(
            val text: String,
            val startChar: Int,
            val wordIndex: Int,
            val xOffset: Float,
            val width: Float,
        )

        /** One wrapped row with its cached width and word spans. */
        private class RowLayout(
            val text: String,
            val startChar: Int,
            val width: Float,
            val words: List<WordSpan>,
        )

        /** One line laid out: wrapped rows, sub rows, and its place in the block. */
        private class Block(
            val timed: LyricsVideoPlan.TimedLine,
            val rows: List<RowLayout>,
            val subRows: List<Pair<String, Float>>,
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
            val baseSize = LyricsVideoLayout.activeFontSize(longest, plan.lines.size)
            // Poster type runs larger; wrapping is measured at the drawn
            // size, so rows still fit and nothing is cut to make room.
            activeSize = baseSize * if (style == LyricsVideoStyle.BOLD_POSTER) 1.08f else 1f
            subSize = baseSize * 0.46f
            configureLyricPaint(textPaint, textColor)
            subPaint.textSize = subSize
            // Wrap inside a reserve so the active line's focus scale still
            // fits the frame: rows are laid out once, then scaled to focus.
            val wrapWidth = CONTENT_W / FOCUS_SCALE
            var cursor = 0f
            blocks = plan.lines.map { timed ->
                var wordIndex = 0
                val rows = LyricsVideoLayout.wrap(timed.line.text, wrapWidth) {
                    textPaint.measureText(it)
                }.map { row ->
                    val words = Regex("\\S+").findAll(row.text).map { match ->
                        WordSpan(
                            text = match.value,
                            startChar = row.startChar + match.range.first,
                            wordIndex = wordIndex++,
                            xOffset = textPaint.measureText(
                                row.text.substring(0, match.range.first),
                            ),
                            width = textPaint.measureText(match.value),
                        )
                    }.toList()
                    RowLayout(row.text, row.startChar, textPaint.measureText(row.text), words)
                }
                val sub = timed.line.subText?.takeIf { it.isNotBlank() }
                val subRows = if (sub == null) {
                    emptyList()
                } else {
                    LyricsVideoLayout.wrap(sub, wrapWidth) { subPaint.measureText(it) }
                        .map { it.text to subPaint.measureText(it.text) }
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

        /** The sung line's type: the style picks the face and tracking. */
        private fun configureLyricPaint(paint: Paint, color: Int) {
            paint.textSize = activeSize
            paint.color = color
            paint.typeface = if (style == LyricsVideoStyle.ELEGANT_SERIF) {
                serifFace
            } else {
                headingFace
            }
            paint.isFakeBoldText = style == LyricsVideoStyle.BOLD_POSTER
            paint.letterSpacing = when (style) {
                LyricsVideoStyle.BOLD_POSTER -> 0.015f
                LyricsVideoStyle.ELEGANT_SERIF -> 0.01f
                else -> theme.letterSpacing
            }
            paint.clearShadowLayer()
        }

        private fun paintBackdrop(cover: Bitmap?) {
            val bg = Canvas(backdrop)
            if (cover != null) {
                // Full-bleed blurred cover wash under every theme, veiled by
                // the theme's own three-stop gradient so the palette the
                // reader picked still dresses the frame.
                drawBackdrop(bg, cover, 0f, HEIGHT.toFloat())
                fillPaint.shader = LinearGradient(
                    0f, 0f, WIDTH * 0.3f, HEIGHT.toFloat(),
                    intArrayOf(
                        withAlpha(theme.top.toInt(), 172),
                        withAlpha(theme.mid.toInt(), 148),
                        withAlpha(theme.bottom.toInt(), 196),
                    ),
                    floatArrayOf(0f, 0.52f, 1f),
                    Shader.TileMode.CLAMP,
                )
                bg.drawRect(0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat(), fillPaint)
                fillPaint.shader = null
            } else {
                fillPaint.shader = LinearGradient(
                    0f, 0f, WIDTH * 0.35f, HEIGHT.toFloat(),
                    intArrayOf(theme.top.toInt(), theme.mid.toInt(), theme.bottom.toInt()),
                    floatArrayOf(0f, 0.52f, 1f),
                    Shader.TileMode.CLAMP,
                )
                bg.drawRect(0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat(), fillPaint)
                fillPaint.shader = null
                // Gradient mesh: three wide, quiet colour fields.
                glow(bg, WIDTH * 0.14f, HEIGHT * 0.16f, WIDTH * 0.85f, accent, 54)
                glow(bg, WIDTH * 0.9f, HEIGHT * 0.44f, WIDTH * 0.8f, secondary, 42)
                glow(bg, WIDTH * 0.3f, HEIGHT * 0.86f, WIDTH * 0.9f, theme.glow.toInt(), 50)
            }
            // The decoration is part of the still: drawn once here at a
            // composed moment, not re-animated (and re-allocated) per frame.
            drawDecoration(bg, DECORATION_TIME_MS)
            paintGrain(bg)
            // Vignette, so the eye settles on the cover and the sung line.
            fillPaint.shader = RadialGradient(
                WIDTH / 2f, HEIGHT * 0.46f, HEIGHT * 0.72f,
                Color.TRANSPARENT, Color.argb(104, 0, 0, 0),
                Shader.TileMode.CLAMP,
            )
            bg.drawRect(0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat(), fillPaint)
            fillPaint.shader = null
            if (theme.glassPanel) {
                rect.set(52f, VIEWPORT_TOP - 44f, WIDTH - 52f, VIEWPORT_BOTTOM + 44f)
                fillPaint.color = Color.argb(104, 10, 14, 24)
                bg.drawRoundRect(rect, 56f, 56f, fillPaint)
                strokePaint.strokeWidth = 3f
                strokePaint.shader = LinearGradient(
                    rect.left, rect.top, rect.left, rect.bottom,
                    withAlpha(accent, 150), withAlpha(accent, 28),
                    Shader.TileMode.CLAMP,
                )
                bg.drawRoundRect(rect, 56f, 56f, strokePaint)
                strokePaint.shader = null
            }
            paintCoverAndTitle(bg, cover)
            paintFooter(bg)
        }

        /** Fine deterministic grain over the still, baked in once. */
        private fun paintGrain(bg: Canvas) {
            var seed = 0x2545F491
            repeat(2600) {
                seed = seed * 1103515245 + 12345
                val x = ((seed ushr 9) % WIDTH).toFloat()
                seed = seed * 1103515245 + 12345
                val y = ((seed ushr 9) % HEIGHT).toFloat()
                fillPaint.color = if (seed and 1 == 0) {
                    Color.argb(13, 255, 255, 255)
                } else {
                    Color.argb(16, 0, 0, 0)
                }
                bg.drawCircle(x, y, 1.4f, fillPaint)
            }
        }

        /**
         * The large cover card, then title and artist centred under it,
         * wrapped and shrunk — never cut — and the theme's accent rule.
         */
        private fun paintCoverAndTitle(bg: Canvas, cover: Bitmap?) {
            val coverX = (WIDTH - COVER_SIZE) / 2f
            glow(
                bg, WIDTH / 2f, COVER_TOP + COVER_SIZE / 2f,
                COVER_SIZE * 0.92f, accent, 66,
            )
            // Soft drop shadow, then the sleeve itself with an accent rim.
            rect.set(
                coverX, COVER_TOP + 22f,
                coverX + COVER_SIZE, COVER_TOP + COVER_SIZE + 22f,
            )
            fillPaint.color = Color.argb(128, 0, 0, 0)
            bg.drawRoundRect(rect, COVER_SIZE * 0.18f, COVER_SIZE * 0.18f, fillPaint)
            drawArtwork(bg, cover, request.song.title, coverX, COVER_TOP, COVER_SIZE, false)
            rect.set(coverX, COVER_TOP, coverX + COVER_SIZE, COVER_TOP + COVER_SIZE)
            strokePaint.strokeWidth = 3f
            strokePaint.color = withAlpha(accent, 96)
            bg.drawRoundRect(rect, COVER_SIZE * 0.18f, COVER_SIZE * 0.18f, strokePaint)

            val textW = WIDTH - MARGIN * 2
            var y = TITLE_TOP
            y += drawWrappedBlock(
                bg, request.song.title, y, textW,
                sizes = floatArrayOf(62f, 56f, 50f, 44f, 38f),
                maxRows = 2, heading = true, color = textColor,
            )
            y += 12f
            y += drawWrappedBlock(
                bg, request.song.artist, y, textW,
                sizes = floatArrayOf(40f, 36f, 32f, 28f, 25f),
                maxRows = 2, heading = false, color = withAlpha(textColor, 208),
            )
            // Accent rule under the title block, the theme's signature line.
            val ruleY = min(y + 30f, VIEWPORT_TOP - 42f)
            fillPaint.shader = LinearGradient(
                WIDTH / 2f - 66f, 0f, WIDTH / 2f + 66f, 0f,
                intArrayOf(Color.TRANSPARENT, accent, Color.TRANSPARENT),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP,
            )
            rect.set(WIDTH / 2f - 66f, ruleY, WIDTH / 2f + 66f, ruleY + 5f)
            bg.drawRoundRect(rect, 2.5f, 2.5f, fillPaint)
            fillPaint.shader = null
        }

        /**
         * Draws [text] centred, wrapped at the largest size in [sizes] that
         * fits [maxRows]; at the smallest size it wraps to however many rows
         * it needs. Returns the height consumed.
         */
        private fun drawWrappedBlock(
            bg: Canvas,
            text: String,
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
                val x = (WIDTH - paint.measureText(row.text)) / 2f
                bg.drawText(row.text, x, top + chosenSize + index * lead, paint)
            }
            return chosenSize + (rows.size - 1).coerceAtLeast(0) * lead
        }

        private fun paintFooter(bg: Canvas) {
            // Progress track; the fill is drawn per frame.
            rect.set(MARGIN, PROGRESS_Y, WIDTH - MARGIN, PROGRESS_Y + 8f)
            fillPaint.color = withAlpha(textColor, 55)
            bg.drawRoundRect(rect, 4f, 4f, fillPaint)
            // UMtify branding on every theme: accent dot, letterspaced word.
            val brand = type.heading(38f, textColor).apply { letterSpacing = 0.14f }
            val brandText = "UMtify"
            val brandW = brand.measureText(brandText)
            val dotR = 9f
            val startX = (WIDTH - brandW - dotR * 2 - 18f) / 2f
            bg.drawCircle(
                startX + dotR, FOOTER_BASELINE - 13f, dotR,
                fillPaint.apply { color = accent },
            )
            bg.drawText(brandText, startX + dotR * 2 + 18f, FOOTER_BASELINE, brand)
        }

        fun draw(positionMs: Long, fraction: Float): Bitmap {
            canvas.drawBitmap(backdrop, 0f, 0f, null)
            drawPassage(positionMs)
            // Progress fill.
            val fillW = (WIDTH - MARGIN * 2) * fraction.coerceIn(0f, 1f)
            if (fillW > 0f) {
                rect.set(MARGIN, PROGRESS_Y, MARGIN + fillW, PROGRESS_Y + 8f)
                fillPaint.color = accent
                canvas.drawRoundRect(rect, 4f, 4f, fillPaint)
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
                val scale = (FOCUS_SCALE - distance * 0.16f).coerceIn(0.86f, FOCUS_SCALE)
                val baseAlpha = when {
                    distance < 0.5f -> 255
                    distance < 1.5f -> 150
                    distance < 2.5f -> 96
                    else -> 54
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
            // Past and upcoming lines stay soft neutral in every style; the
            // style's colour belongs to the line being sung.
            val baseAlpha = if (isActive && style == LyricsVideoStyle.MULTICOLOR_KARAOKE) {
                alpha * 55 / 100
            } else if (isActive && style == LyricsVideoStyle.UNDERLINE_SWEEP) {
                alpha * 80 / 100
            } else {
                alpha
            }
            configureLyricPaint(textPaint, withAlpha(textColor, baseAlpha))
            val sungChars = progress * block.timed.line.text.trim().length
            var y = top + activeSize
            block.rows.forEach { row ->
                val x = if (theme.leftAligned) MARGIN else (WIDTH - row.width) / 2f
                val rowSung = if (row.text.isEmpty()) {
                    0f
                } else {
                    ((sungChars - row.startChar) / row.text.length).coerceIn(0f, 1f)
                }
                if (isActive && style == LyricsVideoStyle.BOLD_POSTER && rowSung > 0f) {
                    rect.set(
                        x - 12f, y - activeSize * 0.94f,
                        x + row.width * rowSung + 12f, y + activeSize * 0.3f,
                    )
                    fillPaint.color = withAlpha(accent, 232)
                    canvas.drawRoundRect(rect, 18f, 18f, fillPaint)
                }
                canvas.drawText(row.text, x, y, textPaint)
                if (isActive && rowSung > 0f) {
                    when (style) {
                        LyricsVideoStyle.MULTICOLOR_KARAOKE -> drawMulticolorRow(
                            block, row, x, y, sungChars, alpha,
                        )
                        LyricsVideoStyle.ELEGANT_SERIF,
                        LyricsVideoStyle.SOFT_GLOW,
                        -> {
                            configureLyricPaint(sweepPaint, withAlpha(accent, alpha))
                            if (style == LyricsVideoStyle.SOFT_GLOW) {
                                sweepPaint.setShadowLayer(
                                    activeSize * 0.34f, 0f, 0f, withAlpha(accent, 190),
                                )
                            }
                            canvas.save()
                            canvas.clipRect(
                                x, y - activeSize * 1.3f,
                                x + row.width * rowSung, y + activeSize * 0.45f,
                            )
                            canvas.drawText(row.text, x, y, sweepPaint)
                            canvas.restore()
                            sweepPaint.clearShadowLayer()
                        }
                        LyricsVideoStyle.BOLD_POSTER -> {
                            configureLyricPaint(sweepPaint, withAlpha(bottomColor, alpha))
                            canvas.save()
                            canvas.clipRect(
                                x, y - activeSize * 1.3f,
                                x + row.width * rowSung, y + activeSize * 0.45f,
                            )
                            canvas.drawText(row.text, x, y, sweepPaint)
                            canvas.restore()
                        }
                        LyricsVideoStyle.UNDERLINE_SWEEP -> {
                            rect.set(
                                x, y + activeSize * 0.22f,
                                x + row.width * rowSung, y + activeSize * 0.22f + 8f,
                            )
                            fillPaint.color = withAlpha(accent, alpha)
                            canvas.drawRoundRect(rect, 4f, 4f, fillPaint)
                            configureLyricPaint(sweepPaint, withAlpha(textColor, alpha))
                            canvas.save()
                            canvas.clipRect(
                                x, y - activeSize * 1.3f,
                                x + row.width * rowSung, y + activeSize * 0.45f,
                            )
                            canvas.drawText(row.text, x, y, sweepPaint)
                            canvas.restore()
                        }
                    }
                }
                y += activeSize * ROW_LEAD
            }
            if (block.subRows.isNotEmpty()) {
                subPaint.color = withAlpha(textColor, alpha * 3 / 4)
                var subY = top + block.rows.size * activeSize * ROW_LEAD +
                    activeSize * 0.16f + subSize
                block.subRows.forEach { (rowText, rowWidth) ->
                    val x = if (theme.leftAligned) MARGIN else (WIDTH - rowWidth) / 2f
                    canvas.drawText(rowText, x, subY, subPaint)
                    subY += subSize * SUB_LEAD
                }
            }
            canvas.restore()
        }

        /**
         * The player's multicolor look: each sung word in its palette colour
         * (seeded by the line's start second), the word being sung sweeping
         * in, upcoming words still soft neutral underneath.
         */
        private fun drawMulticolorRow(
            block: Block,
            row: RowLayout,
            x: Float,
            y: Float,
            sungChars: Float,
            alpha: Int,
        ) {
            configureLyricPaint(wordPaint, textColor)
            val lineStartMs = block.timed.line.startMs ?: block.timed.startMs
            row.words.forEach { word ->
                val wordSung = ((sungChars - word.startChar) / word.text.length)
                    .coerceIn(0f, 1f)
                if (wordSung <= 0f) return@forEach
                wordPaint.color = withAlpha(
                    lyricsVideoWordColor(lineStartMs, word.wordIndex).toInt(), alpha,
                )
                if (wordSung >= 1f) {
                    canvas.drawText(word.text, x + word.xOffset, y, wordPaint)
                } else {
                    canvas.save()
                    canvas.clipRect(
                        x + word.xOffset, y - activeSize * 1.3f,
                        x + word.xOffset + word.width * wordSung,
                        y + activeSize * 0.45f,
                    )
                    canvas.drawText(word.text, x + word.xOffset, y, wordPaint)
                    canvas.restore()
                }
            }
        }

        // ── Theme decoration, composed once into the backdrop ────────────

        private fun drawDecoration(bg: Canvas, elapsedMs: Long) {
            val t = elapsedMs / 1000f
            // Every theme breathes once, in the still: a quiet glow behind
            // the passage.
            glow(bg, WIDTH / 2f, HEIGHT * 0.62f, WIDTH * 0.8f, theme.glow.toInt(), 58)
            bg.save()
            bg.clipRect(0f, 0f, WIDTH.toFloat(), PROGRESS_Y - 24f)
            when (theme.decoration) {
                LyricsVideoDecoration.COVER_BLUR -> Unit // the cover is the art
                LyricsVideoDecoration.GLASS_PANEL -> {
                    glow(bg, WIDTH * 0.14f, HEIGHT * 0.2f, 340f, secondary, 52)
                    glow(bg, WIDTH * 0.88f, HEIGHT * 0.78f, 380f, accent, 44)
                }
                LyricsVideoDecoration.MINIMAL_RULES -> {
                    fillPaint.color = withAlpha(textColor, 30)
                    for (row in 0..4) {
                        for (col in 0..7) {
                            bg.drawCircle(120f + col * 120f, 990f + row * 150f, 3.5f, fillPaint)
                        }
                    }
                    fillPaint.color = accent
                    rect.set(MARGIN, VIEWPORT_BOTTOM + 30f, MARGIN + 72f, VIEWPORT_BOTTOM + 35f)
                    bg.drawRect(rect, fillPaint)
                }
                LyricsVideoDecoration.AURORA_RIBBONS -> {
                    for (band in 0..2) {
                        path.reset()
                        val baseY = 700f + band * 170f
                        path.moveTo(-60f, baseY)
                        var x = -60f
                        while (x <= WIDTH + 60f) {
                            val y = baseY + sin(x / 240f + t * 0.7f + band * 1.7f) * 90f
                            path.lineTo(x, y)
                            x += 36f
                        }
                        path.lineTo(WIDTH + 60f, baseY + 280f)
                        path.lineTo(-60f, baseY + 280f)
                        path.close()
                        fillPaint.color = withAlpha(
                            if (band == 1) secondary else accent,
                            30 - band * 7,
                        )
                        bg.drawPath(path, fillPaint)
                    }
                }
                LyricsVideoDecoration.NEON_GRID -> {
                    val horizon = VIEWPORT_BOTTOM + 26f
                    strokePaint.strokeWidth = 2.5f
                    strokePaint.color = withAlpha(accent, 110)
                    bg.drawLine(0f, horizon, WIDTH.toFloat(), horizon, strokePaint)
                    strokePaint.color = withAlpha(secondary, 72)
                    for (i in -6..6) {
                        bg.drawLine(
                            WIDTH / 2f + i * 46f, horizon,
                            WIDTH / 2f + i * 210f, HEIGHT.toFloat(), strokePaint,
                        )
                    }
                    for (i in 1..4) {
                        val y = horizon + i * i * 11f
                        bg.drawLine(0f, y, WIDTH.toFloat(), y, strokePaint)
                    }
                    glow(bg, WIDTH / 2f, 330f, 430f, secondary, 54)
                }
                LyricsVideoDecoration.SUNSET_SUN -> {
                    // The sun sits behind the cover card; its halo rings it.
                    val sunY = COVER_TOP + COVER_SIZE / 2f
                    glow(bg, WIDTH / 2f, sunY, 600f, accent, 116)
                    fillPaint.shader = LinearGradient(
                        0f, sunY - 330f, 0f, sunY + 330f,
                        accent, secondary, Shader.TileMode.CLAMP,
                    )
                    bg.drawCircle(WIDTH / 2f, sunY, 330f, fillPaint)
                    fillPaint.shader = null
                    fillPaint.color = withAlpha(theme.bottom.toInt(), 190)
                    for (i in 0..3) {
                        val y = sunY + 120f + i * 52f
                        rect.set(0f, y, WIDTH.toFloat(), y + 10f + i * 5f)
                        bg.drawRect(rect, fillPaint)
                    }
                }
                LyricsVideoDecoration.OCEAN_WAVES -> {
                    for (layer in 0..2) {
                        path.reset()
                        val baseY = VIEWPORT_BOTTOM - 40f + layer * 64f
                        path.moveTo(0f, HEIGHT.toFloat())
                        path.lineTo(0f, baseY)
                        var x = 0f
                        while (x <= WIDTH) {
                            val y = baseY + sin(x / 170f + t * (0.8f + layer * 0.35f)) * 32f
                            path.lineTo(x, y)
                            x += 30f
                        }
                        path.lineTo(WIDTH.toFloat(), HEIGHT.toFloat())
                        path.close()
                        fillPaint.color = withAlpha(
                            if (layer == 0) accent else secondary,
                            34 + layer * 22,
                        )
                        bg.drawPath(path, fillPaint)
                    }
                    glow(bg, WIDTH * 0.82f, 300f, 370f, accent, 50)
                    glow(bg, WIDTH * 0.16f, HEIGHT * 0.58f, 340f, secondary, 36)
                }
                LyricsVideoDecoration.ROSE_PETALS -> {
                    for (i in 0 until 16) {
                        val seedX = ((i * 271) % 980 + 50).toFloat()
                        val fall = ((i * 389) % 1500 + t * (26f + i % 5 * 7f)) % 1650f
                        val x = seedX + sin(t * 0.9f + i * 1.3f) * 36f
                        val y = 200f + fall
                        fillPaint.color = withAlpha(
                            if (i % 2 == 0) accent else secondary, 62,
                        )
                        bg.save()
                        bg.translate(x, y)
                        bg.rotate(sin(t + i) * 40f + i * 23f)
                        rect.set(-26f, -13f, 26f, 13f)
                        bg.drawOval(rect, fillPaint)
                        bg.restore()
                    }
                    glow(bg, WIDTH / 2f, HEIGHT * 0.62f, WIDTH * 0.66f, theme.glow.toInt(), 68)
                }
                LyricsVideoDecoration.EDITORIAL_RULES -> {
                    fillPaint.color = withAlpha(textColor, 42)
                    rect.set(MARGIN, VIEWPORT_TOP - 26f, WIDTH - MARGIN, VIEWPORT_TOP - 24f)
                    bg.drawRect(rect, fillPaint)
                    rect.set(MARGIN, VIEWPORT_BOTTOM + 30f, WIDTH - MARGIN, VIEWPORT_BOTTOM + 32f)
                    bg.drawRect(rect, fillPaint)
                    fillPaint.color = withAlpha(accent, 170)
                    rect.set(MARGIN - 22f, VIEWPORT_TOP - 26f, MARGIN - 18f, VIEWPORT_BOTTOM + 32f)
                    bg.drawRect(rect, fillPaint)
                    val index = type.heading(150f, withAlpha(textColor, 24))
                    val indexText = "01"
                    bg.drawText(
                        indexText,
                        WIDTH - MARGIN - index.measureText(indexText),
                        VIEWPORT_TOP + 150f, index,
                    )
                }
                LyricsVideoDecoration.STARFIELD -> {
                    for (i in 0 until 130) {
                        val x = ((i * 337 + 91) % WIDTH).toFloat()
                        val y = ((i * 521 + 47) % 1660).toFloat()
                        val twinkle = 0.45f + 0.55f *
                            (0.5f + 0.5f * sin(t * (1.2f + i % 7 * 0.31f) + i * 2.1f))
                        fillPaint.color = withAlpha(
                            if (i % 9 == 0) secondary else textColor,
                            (200 * twinkle).toInt(),
                        )
                        bg.drawCircle(x, y, if (i % 11 == 0) 3.4f else 2f, fillPaint)
                    }
                    glow(bg, WIDTH * 0.2f, HEIGHT * 0.3f, 460f, theme.glow.toInt(), 62)
                    glow(bg, WIDTH * 0.84f, HEIGHT * 0.66f, 400f, secondary, 32)
                }
                LyricsVideoDecoration.MIST_LAYERS -> {
                    for (layer in 0..3) {
                        val y = 760f + layer * 240f + sin(t * 0.35f + layer * 1.9f) * 42f
                        val x = WIDTH / 2f + sin(t * 0.22f + layer * 2.4f) * 190f
                        glow(
                            bg, x, y, 560f,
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
                        path.reset()
                        path.moveTo(originX, 0f)
                        path.lineTo(targetX - 150f, VIEWPORT_BOTTOM + 60f)
                        path.lineTo(targetX + 150f, VIEWPORT_BOTTOM + 60f)
                        path.close()
                        fillPaint.shader = LinearGradient(
                            0f, 0f, 0f, VIEWPORT_BOTTOM,
                            withAlpha(if (side == 0) accent else secondary, 54),
                            Color.TRANSPARENT, Shader.TileMode.CLAMP,
                        )
                        bg.drawPath(path, fillPaint)
                        fillPaint.shader = null
                        glow(bg, originX, 30f, 150f, accent, 88)
                    }
                }
            }
            bg.restore()
        }

        private fun glow(
            target: Canvas,
            cx: Float,
            cy: Float,
            radius: Float,
            color: Int,
            alpha: Int,
        ) {
            fillPaint.shader = RadialGradient(
                cx, cy, radius,
                withAlpha(color, alpha), Color.TRANSPARENT,
                Shader.TileMode.CLAMP,
            )
            target.drawRect(0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat(), fillPaint)
            fillPaint.shader = null
        }

        private fun withAlpha(color: Int, alpha: Int): Int =
            Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))

        private fun smoothStep(x: Float): Float = x * x * (3f - 2f * x)

        private companion object {
            const val MARGIN = LyricsVideoFrameLayout.MARGIN_X
            const val CONTENT_W = WIDTH - MARGIN * 2
            const val COVER_TOP = LyricsVideoFrameLayout.COVER_TOP
            const val COVER_SIZE = LyricsVideoFrameLayout.COVER_SIZE
            const val TITLE_TOP = LyricsVideoFrameLayout.TITLE_TOP
            const val VIEWPORT_TOP = LyricsVideoFrameLayout.VIEWPORT_TOP
            const val VIEWPORT_BOTTOM = LyricsVideoFrameLayout.VIEWPORT_BOTTOM
            const val VIEWPORT_CENTER = (VIEWPORT_TOP + VIEWPORT_BOTTOM) / 2f
            const val PROGRESS_Y = LyricsVideoFrameLayout.PROGRESS_Y
            const val FOOTER_BASELINE = LyricsVideoFrameLayout.FOOTER_BASELINE
            const val FOCUS_SCALE = 1.08f
            const val ROW_LEAD = 1.24f
            const val SUB_LEAD = 1.28f
            const val BLOCK_GAP = 0.62f

            /** The composed moment the still decoration is drawn at. */
            const val DECORATION_TIME_MS = 1_200L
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
    private var positionHandle = 0
    private var texCoordHandle = 0
    private lateinit var vertices: FloatBuffer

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
        // Attribute locations and the full-screen quad never change; looking
        // them up and allocating a buffer per frame was pure overhead.
        positionHandle = GLES20.glGetAttribLocation(program, "aPosition")
        texCoordHandle = GLES20.glGetAttribLocation(program, "aTexCoord")
        vertices = ByteBuffer.allocateDirect(16 * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer()
            .put(floatArrayOf(-1f, -1f, 0f, 1f, 1f, -1f, 1f, 1f, -1f, 1f, 0f, 0f, 1f, 1f, 1f, 0f))
            .apply { position(0) }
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
        vertices.position(0)
        GLES20.glEnableVertexAttribArray(positionHandle)
        GLES20.glVertexAttribPointer(positionHandle, 2, GLES20.GL_FLOAT, false, 16, vertices)
        vertices.position(2)
        GLES20.glEnableVertexAttribArray(texCoordHandle)
        GLES20.glVertexAttribPointer(texCoordHandle, 2, GLES20.GL_FLOAT, false, 16, vertices)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(positionHandle)
        GLES20.glDisableVertexAttribArray(texCoordHandle)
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
