/*
 * Copyright (C) 2026 BitChord Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 */

package com.music.bitchord.playback.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.AuxEffectInfo
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import com.music.bitchord.playback.audio.usb.UsbDacManager
import java.nio.ByteBuffer
import kotlin.math.abs

/**
 * Pure decision for the dedicated bit-perfect sink path (Phase 4, item 15).
 *
 * The direct path owns an [AudioTrack] at the decoder's exact encoding,
 * sample rate and channel mask, bypassing [PrecisionAudioSink], the DSP
 * chain, Sonic and SilenceSkipping. It may only engage when every condition
 * that could alter samples is absent *and* Android 14+'s bit-perfect mixer
 * can be pinned to that exact format — otherwise the honest answer is the
 * delegate path with a capability-only label, never a "direct" claim over a
 * framework-mixed route.
 */
object DirectPathDecision {

    data class Inputs(
        /** Only the session-owning (audible) player's sink may go direct. */
        val eligible: Boolean,
        val bitPerfectEffective: Boolean,
        val apiLevel: Int,
        val isUsbRoute: Boolean,
        /** Decoder output encoding, or null when not linear PCM. */
        val inputEncoding: PcmEncoding?,
        val sampleRateHz: Int,
        val channelCount: Int,
        /** A supported MIXER_BEHAVIOR_BIT_PERFECT format matches exactly. */
        val exactMixerFormatSupported: Boolean,
        /** Mixer format currently pinned, read back from the framework. */
        val pinnedFormat: UsbDacManager.MixerFormat?,
        val speed: Float = 1f,
        val pitch: Float = 1f,
        val skipSilenceEnabled: Boolean = false,
        /** A previous direct attempt failed; don't retry until reset. */
        val failureLatched: Boolean = false,
        val hasOutputChannelMapping: Boolean = false,
        val isRawPcm: Boolean = true,
    )

    enum class Rejection {
        NOT_ELIGIBLE_PLAYER,
        BIT_PERFECT_OFF,
        API_TOO_OLD,
        NOT_USB_ROUTE,
        NOT_LINEAR_PCM,
        UNSUPPORTED_CHANNELS,
        NO_EXACT_MIXER_FORMAT,
        SPEED_NOT_UNITY,
        SKIP_SILENCE_ON,
        FAILURE_LATCHED,
        CHANNEL_MAPPING,
    }

    /** Null when the direct path may engage; otherwise why it must not. */
    fun rejection(inputs: Inputs): Rejection? = when {
        !inputs.eligible -> Rejection.NOT_ELIGIBLE_PLAYER
        !inputs.bitPerfectEffective -> Rejection.BIT_PERFECT_OFF
        inputs.apiLevel < Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> Rejection.API_TOO_OLD
        !inputs.isUsbRoute -> Rejection.NOT_USB_ROUTE
        !inputs.isRawPcm || inputs.inputEncoding == null || inputs.sampleRateHz <= 0 ->
            Rejection.NOT_LINEAR_PCM
        inputs.channelCount !in 1..2 -> Rejection.UNSUPPORTED_CHANNELS
        inputs.hasOutputChannelMapping -> Rejection.CHANNEL_MAPPING
        inputs.speed != 1f || inputs.pitch != 1f -> Rejection.SPEED_NOT_UNITY
        inputs.skipSilenceEnabled -> Rejection.SKIP_SILENCE_ON
        inputs.failureLatched -> Rejection.FAILURE_LATCHED
        !inputs.exactMixerFormatSupported && !isExactMixerMatch(inputs) ->
            Rejection.NO_EXACT_MIXER_FORMAT
        else -> null
    }

    fun shouldUseDirectPath(inputs: Inputs): Boolean = rejection(inputs) == null

    /** Whether [Inputs.pinnedFormat] is exactly the format the track will use. */
    fun isExactMixerMatch(inputs: Inputs): Boolean {
        val pinned = inputs.pinnedFormat ?: return false
        val encoding = inputs.inputEncoding ?: return false
        return pinned.isBitPerfect &&
            pinned.sampleRateHz == inputs.sampleRateHz &&
            pinned.channelMask == channelMaskFor(inputs.channelCount) &&
            pinned.encoding == androidEncoding(encoding)
    }

    fun channelMaskFor(channelCount: Int): Int = when (channelCount) {
        1 -> AudioFormat.CHANNEL_OUT_MONO
        2 -> AudioFormat.CHANNEL_OUT_STEREO
        else -> 0
    }

    /** Android [AudioFormat] encoding for a decoder [PcmEncoding], unchanged. */
    fun androidEncoding(encoding: PcmEncoding): Int = when (encoding) {
        PcmEncoding.PCM_16BIT -> AudioFormat.ENCODING_PCM_16BIT
        PcmEncoding.PCM_24BIT_PACKED -> AudioFormat.ENCODING_PCM_24BIT_PACKED
        PcmEncoding.PCM_32BIT -> AudioFormat.ENCODING_PCM_32BIT
        PcmEncoding.PCM_FLOAT -> AudioFormat.ENCODING_PCM_FLOAT
    }
}

/**
 * The one place output-path labels are worded, so the Pipeline sheet can
 * never claim more than was verified:
 *
 * - "Bit-Perfect (verified mixer pin)" only when the direct sink is active
 *   *and* the pinned mixer format and routed device were read back matching.
 * - "Bit-Transparent (Float)" for the delegate path when float carries the
 *   decoder's samples exactly but the mixer was not verified bit-perfect.
 * - Capability-only wording when a direct profile merely exists.
 */
object BitPerfectLabels {

    fun label(
        directPathActive: Boolean,
        directPathVerified: Boolean,
        bitPerfectEffective: Boolean,
        outputExact: Boolean,
        actualEncoding: Int?,
        directCapable: Boolean,
    ): String = when {
        directPathActive && directPathVerified -> "Bit-Perfect (verified mixer pin)"
        directPathActive -> "Direct AudioTrack (mixer pin not verified)"
        bitPerfectEffective && outputExact &&
            actualEncoding == AudioFormat.ENCODING_PCM_FLOAT -> "Bit-Transparent (Float)"
        directCapable -> "Direct-capable profile reported; actual path not verified"
        else -> "Framework Mixed"
    }
}

/**
 * Pure position accounting for [DirectBitPerfectSink]: frames written vs
 * frames played (from `AudioTrack.playbackHeadPosition`, unwrapped by the
 * caller), anchored to buffer presentation times.
 *
 * A segment anchors written-frame counts to a presentation time. A new
 * buffer whose pts disagrees with the segment by more than
 * [DISCONTINUITY_THRESHOLD_US] (seek without flush, gapless period offset)
 * re-anchors the segment so the written end maps to the new pts — the same
 * resync Media3's DefaultAudioSink performs — rather than letting the
 * position clock drift from the sound.
 */
class DirectPositionTracker(private val sampleRateHz: Int) {

    var framesWritten: Long = 0L
        private set

    private var segmentStartPtsUs: Long = UNSET
    private var segmentStartFrame: Long = 0L
    private var playedBaseFrames: Long = 0L
    private var endOfStream: Boolean = false

    /** Records [frames] newly written frames from a buffer stamped [ptsUs]. */
    fun onFramesWritten(ptsUs: Long, frames: Long, isNewBuffer: Boolean) {
        if (frames <= 0L) return
        if (segmentStartPtsUs == UNSET) {
            segmentStartPtsUs = ptsUs
            segmentStartFrame = framesWritten
        } else if (isNewBuffer) {
            val expectedPtsUs = segmentStartPtsUs + framesToUs(framesWritten - segmentStartFrame)
            if (abs(ptsUs - expectedPtsUs) > DISCONTINUITY_THRESHOLD_US) {
                segmentStartPtsUs = ptsUs - framesToUs(framesWritten - segmentStartFrame)
            }
        }
        framesWritten += frames
    }

    /** Next buffer's pts becomes the new anchor; buffered frames play out first. */
    fun onDiscontinuity() {
        segmentStartPtsUs = UNSET
    }

    /** Queued frames are discarded; [headFrames] is the current playback head. */
    fun onFlush(headFrames: Long) {
        framesWritten = 0L
        segmentStartPtsUs = UNSET
        segmentStartFrame = 0L
        playedBaseFrames = headFrames
        endOfStream = false
    }

    /** A fresh AudioTrack: its head starts at zero. */
    fun onReset() {
        framesWritten = 0L
        segmentStartPtsUs = UNSET
        segmentStartFrame = 0L
        playedBaseFrames = 0L
        endOfStream = false
    }

    fun onPlayToEndOfStream() {
        endOfStream = true
    }

    /** Frames played since the last flush/reset, from the unwrapped head. */
    fun playedFrames(headFrames: Long): Long {
        // Some OEMs reset the head on flush; a head behind the baseline is
        // that reset arriving late, not negative playback.
        if (headFrames < playedBaseFrames) playedBaseFrames = headFrames
        return headFrames - playedBaseFrames
    }

    fun hasPendingData(headFrames: Long): Boolean = framesWritten > playedFrames(headFrames)

    fun isEnded(headFrames: Long): Boolean = endOfStream && !hasPendingData(headFrames)

    /**
     * Current position in the buffers' timeline, or null before the first
     * buffer anchors a segment. Capped at the written end; [sourceEnded]
     * does not move it past what was actually written.
     */
    fun positionUs(headFrames: Long, sourceEnded: Boolean): Long? {
        if (segmentStartPtsUs == UNSET) return null
        val played = playedFrames(headFrames).coerceAtMost(framesWritten)
        val position = segmentStartPtsUs + framesToUs(played - segmentStartFrame)
        val writtenEnd = segmentStartPtsUs + framesToUs(framesWritten - segmentStartFrame)
        return position.coerceIn(0L, maxOf(0L, writtenEnd))
    }

    private fun framesToUs(frames: Long): Long =
        if (sampleRateHz > 0) frames * 1_000_000L / sampleRateHz else 0L

    companion object {
        private const val UNSET = Long.MIN_VALUE
        const val DISCONTINUITY_THRESHOLD_US = 200_000L

        /**
         * Unwraps the 32-bit `playbackHeadPosition` frame counter.
         *
         * The head only moves forward, so the unsigned delta from the last
         * raw value is the frames played since — including across the
         * 2^31 wrap. A delta larger than [maxPlausibleDelta] cannot be
         * playback between two polls; it is the head having been reset
         * (flush on some OEMs), and accumulation restarts from the raw value.
         */
        fun unwrapHeadPosition(
            raw: Int,
            lastRaw: Int,
            accumulated: Long,
            maxPlausibleDelta: Long,
        ): Long {
            val delta = (raw.toLong() - lastRaw.toLong()) and 0xFFFF_FFFFL
            return if (delta > maxPlausibleDelta) raw.toLong() else accumulated + delta
        }
    }
}

/** Read-back facts from the direct sink, for [com.music.bitchord.playback.AudioOutputStatus]. */
data class DirectPathTelemetry(
    val active: Boolean,
    val verified: Boolean,
    val detail: String?,
    val routedDeviceName: String?,
    val underrunCount: Int?,
    val bufferSizeBytes: Int?,
    val encoding: Int?,
    val sampleRateHz: Int?,
)

/**
 * Dedicated bit-perfect [AudioSink] owning its own [AudioTrack] at the
 * decoder's exact format (Phase 4, item 15).
 *
 * Raw decoder bytes are written unchanged — no DSP chain, no Sonic, no
 * SilenceSkipping, no fades, unity volume always. Playback parameters other
 * than 1.0x and skip-silence are not honoured here by design: the routing
 * sink ([BitPerfectAudioSink]) only selects this path when both are off,
 * and a mid-stream change takes effect at the next configure, where the
 * decision is re-made. The service already forces both off in Bit-Perfect
 * mode.
 *
 * "Verified" is earned, never assumed: the routing sink confirms the
 * bit-perfect mixer pin by framework read-back before configure
 * ([pinVerified]), and this sink confirms `AudioTrack.getRoutedDevice()`
 * is the USB DAC after play. Until both hold, telemetry says so.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class DirectBitPerfectSink(
    @Suppress("unused") private val context: Context,
) : AudioSink {

    /** Set by the routing sink: mixer pin read back exact for this format. */
    var pinVerified: Boolean = false

    /** The USB DAC the track must route to for the path to count verified. */
    var expectedDevice: AudioDeviceInfo? = null

    /** Telemetry sink, wired by the routing sink. */
    var onTelemetry: ((DirectPathTelemetry) -> Unit)? = null

    /** Called when the routed device proves not to be the expected DAC. */
    var onRoutedDeviceMismatch: (() -> Unit)? = null

    private var listener: AudioSink.Listener? = null
    private var track: AudioTrack? = null
    private var format: Format? = null
    private var encoding: Int = AudioFormat.ENCODING_PCM_16BIT
    private var sampleRateHz: Int = 0
    private var channelMask: Int = AudioFormat.CHANNEL_OUT_STEREO
    private var bytesPerFrame: Int = 4
    private var bufferSizeBytes: Int = 0
    private var tracker: DirectPositionTracker? = null

    private var lastRawHead: Int = 0
    private var accumulatedHead: Long = 0L
    private var playing: Boolean = false
    private var advancingNotified: Boolean = false
    private var lastUnderrunCount: Int = 0
    private var routedDeviceName: String? = null
    private var routedMatches: Boolean = false
    private var mismatchReported: Boolean = false
    private var lastTelemetryPublishMs: Long = 0L

    private var pendingBufferPtsUs: Long = C.TIME_UNSET
    private var outputStreamOffsetUs: Long = 0L
    private var playbackParameters: PlaybackParameters = PlaybackParameters.DEFAULT
    private var skipSilenceEnabled: Boolean = false
    private var audioAttributes: androidx.media3.common.AudioAttributes =
        androidx.media3.common.AudioAttributes.DEFAULT
    private var audioSessionId: Int = 0
    private var preferredDevice: AudioDeviceInfo? = null

    val isActive: Boolean get() = track != null
    val isVerified: Boolean get() = pinVerified && routedMatches

    override fun setListener(listener: AudioSink.Listener) {
        this.listener = listener
    }

    override fun supportsFormat(format: Format): Boolean =
        getFormatSupport(format) != AudioSink.SINK_FORMAT_UNSUPPORTED

    override fun getFormatSupport(format: Format): Int {
        val raw = format.sampleMimeType == null || format.sampleMimeType == MimeTypes.AUDIO_RAW
        return if (raw &&
            PrecisionAudioSink.mapToPcmEncoding(format.pcmEncoding) != null &&
            format.channelCount in 1..2 &&
            format.sampleRate > 0
        ) {
            AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
        } else {
            AudioSink.SINK_FORMAT_UNSUPPORTED
        }
    }

    override fun configure(config: AudioSink.AudioSinkConfig) {
        val input = config.format
        val pcmEncoding = PrecisionAudioSink.mapToPcmEncoding(input.pcmEncoding)
            ?: throw AudioSink.ConfigurationException("Not linear PCM", input)
        releaseTrack()
        format = input
        sampleRateHz = input.sampleRate
        channelMask = DirectPathDecision.channelMaskFor(input.channelCount)
        encoding = DirectPathDecision.androidEncoding(pcmEncoding)
        bytesPerFrame = pcmEncoding.bytesPerFrame(input.channelCount)

        val minBuffer = AudioTrack.getMinBufferSize(sampleRateHz, channelMask, encoding)
        if (minBuffer <= 0) {
            throw AudioSink.ConfigurationException(
                "getMinBufferSize failed: $minBuffer",
                input,
            )
        }
        // ~300 ms: enough to ride out decoder jitter without adding the
        // latency (and seek sluggishness) of Media3's larger defaults.
        val targetBuffer = sampleRateHz * BUFFER_MS / 1000 * bytesPerFrame
        bufferSizeBytes = maxOf(minBuffer, targetBuffer)

        val attributes = AudioAttributes.Builder()
            .setUsage(audioAttributes.usage)
            .setContentType(audioAttributes.contentType)
            .setFlags(audioAttributes.flags)
            .build()
        val audioFormat = AudioFormat.Builder()
            .setSampleRate(sampleRateHz)
            .setChannelMask(channelMask)
            .setEncoding(encoding)
            .build()
        val builder = AudioTrack.Builder()
            .setAudioAttributes(attributes)
            .setAudioFormat(audioFormat)
            .setBufferSizeInBytes(bufferSizeBytes)
            .setTransferMode(AudioTrack.MODE_STREAM)
            // A bit-perfect mixer only attaches to PERFORMANCE_MODE_NONE
            // tracks; LOW_LATENCY would silently take the mixed path.
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_NONE)
        if (audioSessionId > 0) builder.setSessionId(audioSessionId)

        val created = try {
            builder.build()
        } catch (e: Exception) {
            throw AudioSink.ConfigurationException(e, input)
        }
        if (created.state != AudioTrack.STATE_INITIALIZED) {
            val state = created.state
            created.release()
            throw AudioSink.ConfigurationException(
                "AudioTrack not initialized (state=$state)",
                input,
            )
        }
        track = created
        // Unity volume, unconditionally: attenuation is the DAC's job.
        created.setVolume(1.0f)
        (preferredDevice ?: expectedDevice)?.let { device ->
            runCatching { created.setPreferredDevice(device) }
        }
        if (audioSessionId <= 0) {
            audioSessionId = created.audioSessionId
            listener?.onAudioSessionIdChanged(audioSessionId)
        }
        tracker = DirectPositionTracker(sampleRateHz)
        lastRawHead = 0
        accumulatedHead = 0L
        playing = false
        advancingNotified = false
        lastUnderrunCount = runCatching { created.underrunCount }.getOrDefault(0)
        routedDeviceName = null
        routedMatches = false
        mismatchReported = false
        pendingBufferPtsUs = C.TIME_UNSET
        listener?.onAudioTrackInitialized(
            AudioSink.AudioTrackConfig(
                encoding,
                sampleRateHz,
                channelMask,
                false,
                false,
                bufferSizeBytes,
            ),
        )
        publishTelemetry(force = true)
    }

    override fun play() {
        val audioTrack = track ?: return
        if (!playing) {
            runCatching { audioTrack.play() }
                .onFailure { Log.w(TAG, "AudioTrack.play failed", it) }
            playing = true
        }
        refreshRoutedDevice()
        publishTelemetry(force = true)
    }

    override fun pause() {
        val audioTrack = track ?: return
        if (playing) {
            runCatching { audioTrack.pause() }
            playing = false
        }
    }

    override fun handleBuffer(
        buffer: ByteBuffer,
        presentationTimeUs: Long,
        encodedAccessUnitCount: Int,
    ): Boolean {
        val audioTrack = track ?: return false
        val positionTracker = tracker ?: return false
        // Drop an incomplete trailing frame rather than stall on it.
        val writableBytes = buffer.remaining() - buffer.remaining() % bytesPerFrame
        if (writableBytes <= 0) {
            buffer.position(buffer.limit())
            return true
        }
        val isNewBuffer = pendingBufferPtsUs != presentationTimeUs
        val written = audioTrack.write(buffer, writableBytes, AudioTrack.WRITE_NON_BLOCKING)
        if (written < 0) {
            throw AudioSink.WriteException(
                written,
                requireNotNull(format),
                written == AudioTrack.ERROR_INVALID_OPERATION,
            )
        }
        if (written > 0) {
            // AudioTrack.write(ByteBuffer, …) does not advance the position.
            buffer.position(buffer.position() + written)
            positionTracker.onFramesWritten(
                ptsUs = presentationTimeUs + outputStreamOffsetUs,
                frames = (written / bytesPerFrame).toLong(),
                isNewBuffer = isNewBuffer,
            )
        }
        val consumed = !buffer.hasRemaining()
        pendingBufferPtsUs = if (consumed) C.TIME_UNSET else presentationTimeUs
        maybeNotifyAdvancing()
        publishTelemetryThrottled()
        return consumed
    }

    override fun playToEndOfStream() {
        tracker?.onPlayToEndOfStream()
    }

    override fun isEnded(): Boolean = tracker?.isEnded(pollHead()) ?: true

    override fun hasPendingData(): Boolean = tracker?.hasPendingData(pollHead()) ?: false

    override fun getCurrentPositionUs(sourceEnded: Boolean): Long =
        tracker?.positionUs(pollHead(), sourceEnded)
            ?: AudioSink.CURRENT_POSITION_NOT_SET

    override fun handleDiscontinuity() {
        tracker?.onDiscontinuity()
        pendingBufferPtsUs = C.TIME_UNSET
    }

    override fun setOutputStreamOffsetUs(outputStreamOffsetUs: Long) {
        this.outputStreamOffsetUs = outputStreamOffsetUs
    }

    override fun flush() {
        val audioTrack = track
        if (audioTrack != null) {
            runCatching {
                audioTrack.pause()
                audioTrack.flush()
            }
            playing = false
            // Re-baseline the head after the flush discards queued frames.
            lastRawHead = runCatching { audioTrack.playbackHeadPosition }.getOrDefault(0)
            accumulatedHead = lastRawHead.toLong()
            lastUnderrunCount = runCatching { audioTrack.underrunCount }.getOrDefault(0)
        }
        tracker?.onFlush(accumulatedHead)
        advancingNotified = false
        pendingBufferPtsUs = C.TIME_UNSET
    }

    override fun reset() {
        releaseTrack()
        tracker?.onReset()
        tracker = null
        format = null
        playing = false
        pinVerified = false
        routedMatches = false
        routedDeviceName = null
        publishTelemetry(force = true)
    }

    override fun release() {
        reset()
    }

    private fun releaseTrack() {
        val audioTrack = track ?: return
        track = null
        runCatching {
            audioTrack.pause()
            audioTrack.flush()
            audioTrack.release()
        }
        listener?.onAudioTrackReleased(
            AudioSink.AudioTrackConfig(
                encoding,
                sampleRateHz,
                channelMask,
                false,
                false,
                bufferSizeBytes,
            ),
        )
    }

    override fun setPlaybackParameters(playbackParameters: PlaybackParameters) {
        // Stored, not applied: this path is 1.0x-only by construction (see
        // class doc). The routing sink re-decides at the next configure.
        if (playbackParameters.speed != 1f || playbackParameters.pitch != 1f) {
            Log.w(
                TAG,
                "Direct path ignoring playback parameters " +
                    "${playbackParameters.speed}x/${playbackParameters.pitch} until next configure",
            )
        }
        this.playbackParameters = playbackParameters
    }

    override fun getPlaybackParameters(): PlaybackParameters = playbackParameters

    override fun setSkipSilenceEnabled(skipSilenceEnabled: Boolean) {
        // Never honoured here — skipping silence alters the stream. The
        // routing decision excludes this path when it is on.
        if (this.skipSilenceEnabled != skipSilenceEnabled) {
            this.skipSilenceEnabled = skipSilenceEnabled
            listener?.onSkipSilenceEnabledChanged(skipSilenceEnabled)
        }
    }

    override fun getSkipSilenceEnabled(): Boolean = skipSilenceEnabled

    override fun setAudioAttributes(audioAttributes: androidx.media3.common.AudioAttributes) {
        this.audioAttributes = audioAttributes
    }

    override fun getAudioAttributes(): androidx.media3.common.AudioAttributes = audioAttributes

    override fun setAudioSessionId(audioSessionId: Int) {
        this.audioSessionId = audioSessionId
    }

    override fun setAuxEffectInfo(auxEffectInfo: AuxEffectInfo) {
        // Deliberately ignored: an aux effect on this track would alter the
        // samples the path exists to keep exact. Phase 2 detaches external
        // effect sessions while Bit-Perfect is active.
    }

    override fun setPreferredDevice(audioDeviceInfo: AudioDeviceInfo?) {
        preferredDevice = audioDeviceInfo
        val audioTrack = track ?: return
        runCatching { audioTrack.setPreferredDevice(audioDeviceInfo) }
        refreshRoutedDevice()
    }

    override fun getAudioTrackBufferSizeUs(): Long =
        if (sampleRateHz > 0 && bytesPerFrame > 0) {
            bufferSizeBytes.toLong() / bytesPerFrame * 1_000_000L / sampleRateHz
        } else {
            0L
        }

    override fun enableTunnelingV21() = Unit

    override fun disableTunneling() = Unit

    override fun setOffloadMode(offloadMode: Int) {
        // Never offloaded: offload hands the stream to the DSP and the
        // mixer pin no longer describes the path.
    }

    override fun setVolume(volume: Float) {
        // Unity always; see class doc.
        track?.setVolume(1.0f)
    }

    /** Unwrapped playback head in frames. */
    private fun pollHead(): Long {
        val audioTrack = track ?: return accumulatedHead
        val raw = runCatching { audioTrack.playbackHeadPosition }.getOrDefault(lastRawHead)
        // Between polls at most a buffer plus a second of playback can pass.
        val maxPlausibleDelta = (bufferSizeBytes / maxOf(1, bytesPerFrame)).toLong() +
            sampleRateHz.toLong()
        accumulatedHead = DirectPositionTracker.unwrapHeadPosition(
            raw = raw,
            lastRaw = lastRawHead,
            accumulated = accumulatedHead,
            maxPlausibleDelta = maxOf(maxPlausibleDelta, 1L),
        )
        lastRawHead = raw
        return accumulatedHead
    }

    private fun maybeNotifyAdvancing() {
        if (advancingNotified) return
        val positionTracker = tracker ?: return
        if (positionTracker.playedFrames(pollHead()) > 0L) {
            advancingNotified = true
            listener?.onPositionAdvancing(SystemClock.elapsedRealtime())
        }
    }

    private fun refreshRoutedDevice() {
        val audioTrack = track ?: return
        val routed = runCatching { audioTrack.routedDevice }.getOrNull() ?: return
        routedDeviceName = routed.productName?.toString()?.takeIf { it.isNotBlank() }
        val expected = expectedDevice
        routedMatches = expected != null && routed.id == expected.id
        if (!routedMatches && expected != null && !mismatchReported) {
            // Keep playing (yanking the track mid-stream would drop audio),
            // but the path is not verified and the routing sink latches the
            // failure so the next configure falls back to the delegate.
            mismatchReported = true
            Log.w(
                TAG,
                "Direct track routed to ${routed.productName} (id=${routed.id}), " +
                    "expected USB DAC ${expected.productName} (id=${expected.id}); " +
                    "not verified, falling back at next configure",
            )
            onRoutedDeviceMismatch?.invoke()
        }
    }

    private fun publishTelemetryThrottled() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastTelemetryPublishMs < TELEMETRY_INTERVAL_MS) return
        refreshRoutedDevice()
        checkUnderruns()
        publishTelemetry(force = false)
    }

    private fun checkUnderruns() {
        val audioTrack = track ?: return
        val underruns = runCatching { audioTrack.underrunCount }.getOrDefault(lastUnderrunCount)
        if (underruns > lastUnderrunCount) {
            val elapsedMs = SystemClock.elapsedRealtime() - lastTelemetryPublishMs
            listener?.onUnderrun(bufferSizeBytes, getAudioTrackBufferSizeUs(), elapsedMs)
        }
        lastUnderrunCount = underruns
    }

    fun publishTelemetry(force: Boolean) {
        if (!force && SystemClock.elapsedRealtime() - lastTelemetryPublishMs < TELEMETRY_INTERVAL_MS) {
            return
        }
        lastTelemetryPublishMs = SystemClock.elapsedRealtime()
        val active = isActive
        onTelemetry?.invoke(
            DirectPathTelemetry(
                active = active,
                verified = active && isVerified,
                detail = when {
                    !active -> null
                    isVerified -> "Bit-Perfect (verified mixer pin)"
                    !pinVerified -> "Direct AudioTrack; mixer pin not verified"
                    else -> "Direct AudioTrack; routed device not verified"
                },
                routedDeviceName = routedDeviceName,
                underrunCount = track?.let {
                    runCatching { it.underrunCount }.getOrNull()
                },
                bufferSizeBytes = if (active) bufferSizeBytes else null,
                encoding = if (active) encoding else null,
                sampleRateHz = if (active) sampleRateHz else null,
            ),
        )
    }

    private companion object {
        const val TAG = "DirectBitPerfectSink"
        const val BUFFER_MS = 300
        const val TELEMETRY_INTERVAL_MS = 1_000L
    }
}
