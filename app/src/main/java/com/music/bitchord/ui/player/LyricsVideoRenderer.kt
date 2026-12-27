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
     * vignette, the header cover with title and artist beside it, the
     * elegant inner border frame, the seekbar track and the brand — is
     * baked once into [backdrop]. A frame then costs one backdrop blit,
     * the passage, and the seekbar fill, thumb and time labels, with
     * paints, rects, paths and text measurements all reused or cached:
     * the hot loop allocates nothing. The composition fills the frame
     * top-to-bottom: header at the top, the lyric viewport owning the
     * full remaining height, seekbar and brand at the bottom. The sung
     * line is large and centred while the passage scrolls smoothly;
     * a passage shorter than the viewport is distributed across it, and
     * scrolling clamps at both ends, so there is never a dead band.
     * Lines wrap in full; nothing is ever ellipsised.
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

        // Seekbar dressing, built once: gradient fill in the theme accent,
        // time labels, and the total-time label measured a single time.
        private val seekFillShader = LinearGradient(
            LyricsVideoFrameLayout.seekLeft, 0f,
            LyricsVideoFrameLayout.seekRight, 0f,
            secondary, accent, Shader.TileMode.CLAMP,
        )
        private val timePaint = type.body(34f, withAlpha(textColor, 205))
        private val totalTimeLabel = LyricsVideoLayout.seekTimeLabel(plan.durationMs)
        private val totalTimeWidth = timePaint.measureText(totalTimeLabel)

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
            var top: Float,
            val height: Float,
        ) {
            val center: Float get() = top + height / 2f
        }

        private val activeSize: Float
        private val subSize: Float
        private val blocks: List<Block>

        /** Passage height including distributed gaps; set in init. */
        private var contentHeight = 0f

        init {
            val longest = plan.lines.maxOfOrNull { it.line.text.length } ?: 0
            val baseSize = LyricsVideoLayout.activeFontSize(longest, plan.lines.size)
            // Poster type runs larger; wrapping is measured at the drawn
            // size, so rows still fit and nothing is cut to make room.
            activeSize = baseSize * if (style == LyricsVideoStyle.BOLD_POSTER) 1.06f else 1f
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
            // Distribute a short passage across the whole viewport: spare
            // height becomes inter-block gap (capped), so few-line shares
            // run top-to-bottom instead of clustering at the centre.
            val blocksHeight = blocks.sumOf { it.height.toDouble() }.toFloat()
            val gap = LyricsVideoLayout.distributedGap(
                blocksHeight = blocksHeight,
                viewportHeight = LyricsVideoFrameLayout.viewportHeight,
                blockCount = blocks.size,
                baseGap = activeSize * BLOCK_GAP,
                maxGap = activeSize * MAX_BLOCK_GAP,
            )
            var distributedTop = 0f
            blocks.forEach { block ->
                block.top = distributedTop
                distributedTop += block.height + gap
            }
            contentHeight = if (blocks.isEmpty()) {
                0f
            } else {
                distributedTop - gap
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
                // Frosted fill behind the passage only; the border frame
                // drawn over everything is the one outline, so glass
                // themes do not grow a second box inside it.
                rect.set(
                    MARGIN - 24f, VIEWPORT_TOP - 24f,
                    WIDTH - MARGIN + 24f, VIEWPORT_BOTTOM + 24f,
                )
                fillPaint.color = Color.argb(88, 10, 14, 24)
                bg.drawRoundRect(rect, 44f, 44f, fillPaint)
            }
            paintCoverAndTitle(bg, cover)
            paintFooter(bg)
            paintBorderFrame(bg)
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
         * The header: cover card on the left, title and artist beside it,
         * vertically centred against the sleeve and wrapped/shrunk — never
         * cut. A horizontal header keeps the top band compact so the
         * lyrics own the full remaining height below it. No rule is drawn
         * under or across anything; the border frame is the only line.
         */
        private fun paintCoverAndTitle(bg: Canvas, cover: Bitmap?) {
            val coverX = MARGIN
            glow(
                bg, coverX + COVER_SIZE / 2f, COVER_TOP + COVER_SIZE / 2f,
                COVER_SIZE * 0.95f, accent, 66,
            )
            // Soft drop shadow, then the sleeve itself with an accent rim.
            rect.set(
                coverX, COVER_TOP + 18f,
                coverX + COVER_SIZE, COVER_TOP + COVER_SIZE + 18f,
            )
            fillPaint.color = Color.argb(128, 0, 0, 0)
            bg.drawRoundRect(rect, COVER_SIZE * 0.16f, COVER_SIZE * 0.16f, fillPaint)
            drawArtwork(bg, cover, request.song.title, coverX, COVER_TOP, COVER_SIZE, false)
            rect.set(coverX, COVER_TOP, coverX + COVER_SIZE, COVER_TOP + COVER_SIZE)
            strokePaint.strokeWidth = 3f
            strokePaint.color = withAlpha(accent, 110)
            bg.drawRoundRect(rect, COVER_SIZE * 0.16f, COVER_SIZE * 0.16f, strokePaint)

            val textX = coverX + COVER_SIZE + 60f
            val textW = WIDTH - MARGIN - textX
            val title = wrappedBlock(
                request.song.title, textW,
                sizes = floatArrayOf(68f, 60f, 52f, 46f, 40f, 34f),
                maxRows = 2, heading = true, color = textColor,
            )
            val artist = wrappedBlock(
                request.song.artist, textW,
                sizes = floatArrayOf(42f, 38f, 34f, 30f, 27f),
                maxRows = 2, heading = false, color = withAlpha(accent, 238),
            )
            val gap = 16f
            val blockH = title.height + gap + artist.height
            var y = COVER_TOP + (COVER_SIZE - blockH) / 2f
            y += drawWrappedBlock(bg, title, textX, y)
            y += gap
            drawWrappedBlock(bg, artist, textX, y)
        }

        /** A wrapped header text block, measured before it is drawn. */
        private class WrappedBlock(
            val rows: List<LyricsVideoLayout.WrappedRow>,
            val size: Float,
            val paint: Paint,
        ) {
            val lead: Float get() = size * 1.16f
            val height: Float
                get() = size + (rows.size - 1).coerceAtLeast(0) * lead
        }

        /**
         * Wraps [text] at the largest size in [sizes] that fits [maxRows];
         * at the smallest size it wraps to however many rows it needs, so
         * a long title is shrunk and wrapped, never ellipsised.
         */
        private fun wrappedBlock(
            text: String,
            width: Float,
            sizes: FloatArray,
            maxRows: Int,
            heading: Boolean,
            color: Int,
        ): WrappedBlock {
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
            return WrappedBlock(rows, chosenSize, paint)
        }

        /** Draws a measured block left-aligned; returns its height. */
        private fun drawWrappedBlock(
            bg: Canvas,
            block: WrappedBlock,
            x: Float,
            top: Float,
        ): Float {
            block.rows.forEachIndexed { index, row ->
                bg.drawText(row.text, x, top + block.size + index * block.lead, block.paint)
            }
            return block.height
        }

        /**
         * The elegant inner border frame every theme wears: a gradient
         * outer hairline just inside the edges, a quieter inner hairline,
         * and a small accent diamond at each corner. Drawn over the still
         * backdrop; the passage is clipped inside it, so no lyric ever
         * crosses the frame.
         */
        private fun paintBorderFrame(bg: Canvas) {
            val outer = LyricsVideoFrameLayout.BORDER_INSET
            val inner = LyricsVideoFrameLayout.BORDER_INNER_INSET
            strokePaint.strokeWidth = 3f
            strokePaint.shader = LinearGradient(
                0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat(),
                intArrayOf(
                    withAlpha(accent, 190),
                    withAlpha(secondary, 120),
                    withAlpha(accent, 190),
                ),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP,
            )
            rect.set(outer, outer, WIDTH - outer, HEIGHT - outer)
            bg.drawRoundRect(
                rect,
                LyricsVideoFrameLayout.BORDER_RADIUS,
                LyricsVideoFrameLayout.BORDER_RADIUS,
                strokePaint,
            )
            strokePaint.shader = null
            strokePaint.strokeWidth = 1.5f
            strokePaint.color = withAlpha(textColor, 64)
            rect.set(inner, inner, WIDTH - inner, HEIGHT - inner)
            bg.drawRoundRect(
                rect,
                LyricsVideoFrameLayout.BORDER_INNER_RADIUS,
                LyricsVideoFrameLayout.BORDER_INNER_RADIUS,
                strokePaint,
            )
            // Corner diamonds on the outer hairline.
            fillPaint.color = withAlpha(accent, 220)
            val corners = floatArrayOf(
                outer, outer, WIDTH - outer, outer,
                outer, HEIGHT - outer, WIDTH - outer, HEIGHT - outer,
            )
            var i = 0
            while (i < corners.size) {
                path.reset()
                path.moveTo(corners[i], corners[i + 1] - 9f)
                path.lineTo(corners[i] + 9f, corners[i + 1])
                path.lineTo(corners[i], corners[i + 1] + 9f)
                path.lineTo(corners[i] - 9f, corners[i + 1])
                path.close()
                bg.drawPath(path, fillPaint)
                i += 2
            }
        }

        private fun paintFooter(bg: Canvas) {
            // Seekbar track: thick and fully rounded, with a soft halo
            // bed under it. The gradient fill, glowing thumb and time
            // labels are drawn per frame over this still track.
            val seek = LyricsVideoFrameLayout
            rect.set(
                seek.seekLeft, seek.SEEK_Y - 7f,
                seek.seekRight, seek.SEEK_Y + seek.SEEK_HEIGHT + 7f,
            )
            fillPaint.color = withAlpha(accent, 26)
            bg.drawRoundRect(rect, 15f, 15f, fillPaint)
            rect.set(seek.seekLeft, seek.SEEK_Y, seek.seekRight, seek.SEEK_Y + seek.SEEK_HEIGHT)
            fillPaint.color = withAlpha(textColor, 58)
            bg.drawRoundRect(rect, seek.SEEK_HEIGHT / 2f, seek.SEEK_HEIGHT / 2f, fillPaint)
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
            drawSeekbar(fraction)
            return bitmap
        }

        /**
         * The seekbar in motion: gradient fill in the theme accent, a
         * glowing thumb (concentric halo, accent ring, bright core), and
         * elapsed / total time labels under the track ends.
         */
        private fun drawSeekbar(fraction: Float) {
            val seek = LyricsVideoFrameLayout
            val f = fraction.coerceIn(0f, 1f)
            val fillW = seek.seekFillWidth(f)
            if (fillW > 0f) {
                // Glow bed first, wider and translucent, then the fill.
                rect.set(
                    seek.seekLeft, seek.SEEK_Y - 6f,
                    seek.seekLeft + fillW, seek.SEEK_Y + seek.SEEK_HEIGHT + 6f,
                )
                fillPaint.color = withAlpha(accent, 64)
                canvas.drawRoundRect(rect, 14f, 14f, fillPaint)
                rect.set(
                    seek.seekLeft, seek.SEEK_Y,
                    seek.seekLeft + fillW, seek.SEEK_Y + seek.SEEK_HEIGHT,
                )
                fillPaint.shader = seekFillShader
                canvas.drawRoundRect(
                    rect, seek.SEEK_HEIGHT / 2f, seek.SEEK_HEIGHT / 2f, fillPaint,
                )
                fillPaint.shader = null
            }
            val thumbX = seek.seekThumbCenterX(f)
            val thumbY = seek.seekCenterY
            fillPaint.color = withAlpha(accent, 52)
            canvas.drawCircle(thumbX, thumbY, seek.SEEK_GLOW_RADIUS, fillPaint)
            fillPaint.color = withAlpha(accent, 84)
            canvas.drawCircle(thumbX, thumbY, seek.SEEK_THUMB_RADIUS + 6f, fillPaint)
            fillPaint.color = accent
            canvas.drawCircle(thumbX, thumbY, seek.SEEK_THUMB_RADIUS, fillPaint)
            fillPaint.color = withAlpha(textColor, 255)
            canvas.drawCircle(thumbX, thumbY, 7f, fillPaint)
            // Time labels: elapsed at the left end, total at the right.
            val elapsed = LyricsVideoLayout.seekTimeLabel(
                (plan.durationMs * f).toLong(),
            )
            canvas.drawText(elapsed, seek.seekLeft, seek.TIME_LABEL_BASELINE, timePaint)
            canvas.drawText(
                totalTimeLabel,
                seek.seekRight - totalTimeWidth,
                seek.TIME_LABEL_BASELINE,
                timePaint,
            )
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
            // Centre the sung line while scrolling, clamped so the
            // passage fills the viewport top-to-bottom at both ends.
            val offsetY = LyricsVideoLayout.scrollOffset(
                focusCenter, contentHeight, VIEWPORT_TOP, VIEWPORT_BOTTOM,
            )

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
                // Neighbours stay near full size so the whole viewport
                // reads as lyrics, not a small cluster around the focus.
                val scale = (FOCUS_SCALE - distance * 0.04f).coerceIn(0.94f, FOCUS_SCALE)
                val baseAlpha = when {
                    distance < 0.5f -> 255
                    distance < 1.5f -> 208
                    distance < 2.5f -> 168
                    distance < 3.5f -> 134
                    else -> 104
                }
                // Fade gently toward the viewport edges so scrolling lines
                // melt out instead of being sliced by the clip.
                val edge = kotlin.math.abs(blockCenterY - VIEWPORT_CENTER) /
                    ((VIEWPORT_BOTTOM - VIEWPORT_TOP) / 2f)
                val alpha = (baseAlpha * (1f - 0.28f * edge * edge)).toInt()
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
            glow(bg, WIDTH / 2f, HEIGHT * 0.55f, WIDTH * 0.8f, theme.glow.toInt(), 58)
            bg.save()
            // Decoration lives inside the border frame and never draws a
            // rule or line across the lyrics: fields, glows and shapes
            // only, all of them behind the passage.
            val inset = LyricsVideoFrameLayout.BORDER_INNER_INSET
            bg.clipRect(inset, inset, WIDTH - inset, HEIGHT - inset)
            when (theme.decoration) {
                LyricsVideoDecoration.COVER_BLUR -> Unit // the cover is the art
                LyricsVideoDecoration.GLASS_PANEL -> {
                    glow(bg, WIDTH * 0.14f, HEIGHT * 0.2f, 340f, secondary, 52)
                    glow(bg, WIDTH * 0.88f, HEIGHT * 0.78f, 380f, accent, 44)
                }
                LyricsVideoDecoration.MINIMAL_RULES -> {
                    // A quiet dot field behind the passage; no rules.
                    fillPaint.color = withAlpha(textColor, 20)
                    for (row in 0..7) {
                        for (col in 0..7) {
                            bg.drawCircle(
                                120f + col * 120f,
                                VIEWPORT_TOP + 60f + row * 158f,
                                3.5f, fillPaint,
                            )
                        }
                    }
                }
                LyricsVideoDecoration.AURORA_RIBBONS -> {
                    for (band in 0..2) {
                        path.reset()
                        val baseY = 560f + band * 330f
                        path.moveTo(-60f, baseY)
                        var x = -60f
                        while (x <= WIDTH + 60f) {
                            val y = baseY + sin(x / 240f + t * 0.7f + band * 1.7f) * 90f
                            path.lineTo(x, y)
                            x += 36f
                        }
                        path.lineTo(WIDTH + 60f, baseY + 430f)
                        path.lineTo(-60f, baseY + 430f)
                        path.close()
                        fillPaint.color = withAlpha(
                            if (band == 1) secondary else accent,
                            22 - band * 5,
                        )
                        bg.drawPath(path, fillPaint)
                    }
                }
                LyricsVideoDecoration.NEON_GRID -> {
                    // Neon rings halo the header cover; the old perspective
                    // grid drew lines across the lyrics and footer, so it
                    // is gone. Glows carry the theme down the frame.
                    val cx = MARGIN + COVER_SIZE / 2f
                    val cy = COVER_TOP + COVER_SIZE / 2f
                    strokePaint.strokeWidth = 3f
                    strokePaint.color = withAlpha(accent, 96)
                    bg.drawCircle(cx, cy, 180f, strokePaint)
                    strokePaint.strokeWidth = 2f
                    strokePaint.color = withAlpha(secondary, 40)
                    bg.drawCircle(cx, cy, 196f, strokePaint)
                    glow(bg, WIDTH * 0.86f, HEIGHT * 0.34f, 420f, secondary, 40)
                    glow(bg, WIDTH * 0.14f, HEIGHT * 0.72f, 460f, accent, 34)
                }
                LyricsVideoDecoration.SUNSET_SUN -> {
                    // The sun sits behind the header cover; its halo rings
                    // the sleeve. No stripe rules across the frame.
                    val sunX = MARGIN + COVER_SIZE / 2f
                    val sunY = COVER_TOP + COVER_SIZE / 2f
                    glow(bg, sunX, sunY, 520f, accent, 110)
                    fillPaint.shader = LinearGradient(
                        0f, sunY - 184f, 0f, sunY + 184f,
                        accent, secondary, Shader.TileMode.CLAMP,
                    )
                    bg.drawCircle(sunX, sunY, 184f, fillPaint)
                    fillPaint.shader = null
                    glow(bg, WIDTH * 0.82f, HEIGHT * 0.68f, 480f, secondary, 38)
                }
                LyricsVideoDecoration.OCEAN_WAVES -> {
                    for (layer in 0..2) {
                        path.reset()
                        val baseY = 1792f + layer * 36f
                        path.moveTo(0f, HEIGHT.toFloat())
                        path.lineTo(0f, baseY)
                        var x = 0f
                        while (x <= WIDTH) {
                            val y = baseY + sin(x / 170f + t * (0.8f + layer * 0.35f)) * 16f
                            path.lineTo(x, y)
                            x += 30f
                        }
                        path.lineTo(WIDTH.toFloat(), HEIGHT.toFloat())
                        path.close()
                        fillPaint.color = withAlpha(
                            if (layer == 0) accent else secondary,
                            26 + layer * 16,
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
                    // Editorial dress is the left-aligned passage and wide
                    // tracking alone. The old horizontal and vertical
                    // rules crossed the lyrics, so they are gone; the
                    // border frame is the only line in the picture.
                    glow(bg, WIDTH * 0.88f, HEIGHT * 0.3f, 420f, theme.glow.toInt(), 44)
                }
                LyricsVideoDecoration.STARFIELD -> {
                    for (i in 0 until 130) {
                        val x = 48f + ((i * 337 + 91) % 984).toFloat()
                        val y = 56f + ((i * 521 + 47) % 1800).toFloat()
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
                        val y = 540f + layer * 340f + sin(t * 0.35f + layer * 1.9f) * 42f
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
                        path.moveTo(originX, 56f)
                        path.lineTo(targetX - 150f, VIEWPORT_BOTTOM + 60f)
                        path.lineTo(targetX + 150f, VIEWPORT_BOTTOM + 60f)
                        path.close()
                        fillPaint.shader = LinearGradient(
                            0f, 0f, 0f, VIEWPORT_BOTTOM,
                            withAlpha(if (side == 0) accent else secondary, 42),
                            Color.TRANSPARENT, Shader.TileMode.CLAMP,
                        )
                        bg.drawPath(path, fillPaint)
                        fillPaint.shader = null
                        glow(bg, originX, 64f, 150f, accent, 80)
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
            const val COVER_TOP = LyricsVideoFrameLayout.HEADER_TOP
            const val COVER_SIZE = LyricsVideoFrameLayout.COVER_SIZE
            const val VIEWPORT_TOP = LyricsVideoFrameLayout.VIEWPORT_TOP
            const val VIEWPORT_BOTTOM = LyricsVideoFrameLayout.VIEWPORT_BOTTOM
            const val VIEWPORT_CENTER = (VIEWPORT_TOP + VIEWPORT_BOTTOM) / 2f
            const val FOOTER_BASELINE = LyricsVideoFrameLayout.FOOTER_BASELINE
            const val FOCUS_SCALE = 1.06f
            const val ROW_LEAD = 1.2f
            const val SUB_LEAD = 1.28f
            const val BLOCK_GAP = 0.52f

            /** Cap on distributed gap, as a multiple of the active size. */
            const val MAX_BLOCK_GAP = 3.4f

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
