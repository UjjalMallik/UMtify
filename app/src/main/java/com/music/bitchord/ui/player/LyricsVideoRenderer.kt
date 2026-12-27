package com.music.bitchord.ui.player

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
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
import com.music.bitchord.ui.replay.ellipsised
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
        style: LyricsCardStyle,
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
            encode(context, request, style, plan, cover, pcm, out) { p ->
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
        style: LyricsCardStyle,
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
            val painter = FramePainter(context, request, style, plan, cover)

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

    private class FramePainter(
        context: Context,
        private val request: LyricsShareRequest,
        private val style: LyricsCardStyle,
        private val plan: LyricsVideoPlan.Plan,
        cover: Bitmap?,
    ) {
        private val type = Fonts(context)
        private val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        private val canvas = Canvas(bitmap)
        private val backdrop = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        private val accent = when (style) {
            LyricsCardStyle.AMBIENT_BLUR -> Color.rgb(120, 200, 255)
            LyricsCardStyle.DEEP_GLASS -> Color.rgb(90, 140, 255)
            LyricsCardStyle.MINIMAL_DARK -> Color.WHITE
            LyricsCardStyle.GOLDEN_AURORA -> Color.rgb(255, 205, 110)
        }

        init {
            val bg = Canvas(backdrop)
            when (style) {
                LyricsCardStyle.AMBIENT_BLUR -> {
                    drawBackdrop(bg, cover, 0f, HEIGHT.toFloat())
                    bg.drawRect(
                        0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat(),
                        Paint().apply { color = Color.argb(110, 8, 10, 16) },
                    )
                }
                LyricsCardStyle.DEEP_GLASS -> gradient(
                    bg, Color.rgb(14, 18, 30), Color.rgb(6, 8, 14),
                )
                LyricsCardStyle.MINIMAL_DARK -> gradient(
                    bg, Color.rgb(18, 18, 24), Color.rgb(8, 8, 10),
                )
                LyricsCardStyle.GOLDEN_AURORA -> gradient(
                    bg, Color.rgb(26, 18, 8), Color.rgb(10, 7, 4),
                )
            }
            // Glass card + header + footer are static; bake them in.
            val glass = RectF(64f, 280f, WIDTH - 64f, HEIGHT - 280f)
            bg.drawRoundRect(
                glass, 56f, 56f,
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(135, 18, 22, 32)
                },
            )
            bg.drawRoundRect(
                glass, 56f, 56f,
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    this.style = Paint.Style.STROKE
                    strokeWidth = 4.5f
                    shader = LinearGradient(
                        glass.left, glass.top, glass.left, glass.bottom,
                        Color.argb(170, 255, 255, 255),
                        Color.argb(35, 255, 255, 255),
                        Shader.TileMode.CLAMP,
                    )
                },
            )
            drawArtwork(bg, cover, request.song.title, 112f, 328f, 128f, false)
            val titlePaint = type.heading(46f, Color.WHITE)
            val artistPaint = type.body(36f, 0xCCFFFFFF.toInt())
            bg.drawText(
                ellipsised(request.song.title, titlePaint, 640f),
                268f, 328f + 56f, titlePaint,
            )
            bg.drawText(
                ellipsised(request.song.artist, artistPaint, 640f),
                268f, 328f + 108f, artistPaint,
            )
            val brand = type.heading(34f, accent).apply { letterSpacing = 0.08f }
            val brandText = "UMtify"
            bg.drawText(
                brandText,
                (WIDTH - brand.measureText(brandText)) / 2f,
                HEIGHT - 330f,
                brand,
            )
        }

        private fun gradient(canvas: Canvas, top: Int, bottom: Int) {
            canvas.drawRect(
                0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat(),
                Paint().apply {
                    shader = LinearGradient(
                        0f, 0f, 0f, HEIGHT.toFloat(), top, bottom,
                        Shader.TileMode.CLAMP,
                    )
                },
            )
        }

        fun draw(positionMs: Long, fraction: Float): Bitmap {
            canvas.drawBitmap(backdrop, 0f, 0f, null)
            // Animated aurora glow drifting behind the card.
            val drift = sin(fraction * Math.PI * 2).toFloat()
            val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(
                    WIDTH / 2f + drift * 180f,
                    HEIGHT * (0.32f + 0.08f * drift),
                    WIDTH * 0.75f,
                    Color.argb(70, Color.red(accent), Color.green(accent), Color.blue(accent)),
                    Color.TRANSPARENT,
                    Shader.TileMode.CLAMP,
                )
            }
            canvas.drawPaint(glow)

            val active = LyricsVideoPlan.activeIndex(plan, positionMs)
            val lines = plan.lines
            val size = when {
                lines.size <= 3 -> 64f
                lines.size <= 5 -> 54f
                else -> 44f
            }
            val lineHeight = size * 1.55f
            var y = HEIGHT / 2f - lines.size * lineHeight / 2f + size
            lines.forEachIndexed { index, timed ->
                val isActive = index == active
                val alpha = when {
                    isActive -> 255
                    index < active -> 110
                    else -> 165
                }
                val paint = type.heading(
                    if (isActive) size * 1.06f else size,
                    Color.argb(alpha, 255, 255, 255),
                )
                val text = ellipsised(timed.line.text, paint, WIDTH - 224f)
                val x = (WIDTH - paint.measureText(text)) / 2f
                canvas.drawText(text, x, y, paint)
                if (isActive) {
                    // Karaoke sweep in the accent colour, word-timed.
                    val progress = LyricsVideoPlan.lineProgress(timed, positionMs)
                    val clipWidth = paint.measureText(text) * progress
                    canvas.save()
                    canvas.clipRect(x, y - size * 1.3f, x + clipWidth, y + size * 0.4f)
                    val sweep = type.heading(size * 1.06f, accent)
                    canvas.drawText(text, x, y, sweep)
                    canvas.restore()
                }
                timed.line.subText?.takeIf { it.isNotBlank() }?.let { sub ->
                    val subPaint = type.body(size * 0.52f, Color.argb(alpha, 255, 255, 255))
                    val subText = ellipsised(sub, subPaint, WIDTH - 224f)
                    canvas.drawText(
                        subText,
                        (WIDTH - subPaint.measureText(subText)) / 2f,
                        y + size * 0.62f,
                        subPaint,
                    )
                }
                y += lineHeight + if (timed.line.subText.isNullOrBlank()) 0f else size * 0.5f
            }

            // Progress bar.
            val bar = RectF(112f, HEIGHT - 390f, WIDTH - 112f, HEIGHT - 382f)
            canvas.drawRoundRect(
                bar, 4f, 4f,
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(60, 255, 255, 255)
                },
            )
            val filled = RectF(bar.left, bar.top, bar.left + bar.width() * fraction, bar.bottom)
            canvas.drawRoundRect(
                filled, 4f, 4f,
                Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent },
            )
            return bitmap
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
