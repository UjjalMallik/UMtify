package com.music.bitchord.playback.audio

import android.util.Log
import com.music.bitchord.BuildConfig
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.playback.AudioBeatTelemetry
import com.music.bitchord.playback.AudioOutputStatus
import com.music.bitchord.playback.EqualizerProcessor
import com.music.bitchord.playback.LoudnessProcessor
import com.music.bitchord.playback.SpatialAudioProcessor
import com.music.bitchord.playback.Surround3dProcessor
import com.music.bitchord.playback.TransitionFilterProcessor

/**
 * Composite DSP chain executing UMtify's custom audio processors in their canonical sequence:
 *
 * AudioBlock(Float32) -> SpatialAudioProcessor -> EqualizerProcessor
 *   -> TransitionFilterProcessor -> Surround3dProcessor -> ClarityProcessor
 *   -> LoudnessProcessor
 *   (normalization + blend trim + final lookahead true-peak limiter)
 *   -> FadeGainProcessor -> AudioBlock(Float32)
 *
 * Operates purely on in-place Float32 audio blocks without intermediate fixed-point quantization,
 * preserving full dynamic range and headroom.
 *
 * ## Why this order (Phase 3, audit H1/H5)
 *
 * Clarity used to run *after* loudness, with +2.2 dB make-up and its own
 * tanh protector. That made it an always-on compressor on loud masters and
 * let it re-raise both sides of a crossfade after the blend trim had taken
 * headroom off. Now every shaping stage — spatial, EQ (preamp included),
 * transition/echo, Clarity — runs before the one final limiter in
 * [LoudnessProcessor], which is engaged explicitly whenever any of them is
 * active, and the fade gain (always <= 1) sits after the limiter so the
 * ceiling is the final authority on each player's level before the OS
 * mixer sums a blend.
 *
 * 3D Surround sits after EQ and the transition filter and before Clarity:
 * the listener's EQ shapes the source before it is spatialized, a crossfade
 * bass-swap/echo is placed in the same room instead of collapsing dry in
 * front of it, and Clarity's presence/air polish (with its -1 dB trim) then
 * works on the finished image. Before [LoudnessProcessor] is mandatory —
 * widening, crossfeed and reflections all raise peaks, and the one final
 * limiter is what bounds them. When 3D is shaping it also suppresses plain
 * [SpatialAudioProcessor] widening below (3D wins; the stored spatial
 * setting is untouched and widening resumes once 3D has ramped fully out),
 * so the two never stack into double width.
 *
 * Loudness normalization runs per sink on purpose: each player levels the
 * track *it* is playing, so the two sides of a crossfade are each levelled
 * for their own song — see [LoudnessProcessor].
 *
 * ## Staying out of the way
 *
 * Every stage here self-bypasses when its own setting is off, returning before
 * it reads a single sample rather than multiplying through by unity. With every
 * stage idle (Clarity included — it ships on) the block leaves byte-identical,
 * which is what lets [PcmBoundary]'s power-of-two scaling round-trip 16- and
 * 24-bit integers unchanged — see `PrecisionAudioSink.publishOutputExactness`.
 * [processFloat] reports whether anything actually modified the block; the
 * sink uses that to decide on TPDF dither for PCM16 output, so idle
 * passthrough is never dithered.
 */
class DspChain(
    val spatial: SpatialAudioProcessor = SpatialAudioProcessor(),
    val equalizer: EqualizerProcessor = EqualizerProcessor(),
    val transition: TransitionFilterProcessor = TransitionFilterProcessor(),
    val loudness: LoudnessProcessor = LoudnessProcessor(),
    val clarity: ClarityProcessor = ClarityProcessor(),
    /** Per-player fade gain: crossfade, pause/resume, sleep fade. See [FadeGainProcessor]. */
    val fade: FadeGainProcessor = FadeGainProcessor(),
    /**
     * 3D Surround spatializer. Declared after [fade] only so existing
     * positional construction keeps compiling; in [processFloat] it runs
     * after the transition filter and before Clarity/loudness. One instance
     * per player, like every other stage — pass a per-player instance from
     * the service so settings reach the audible sink (see
     * [Surround3dProcessor] for the wiring it expects).
     */
    val surround3d: Surround3dProcessor = Surround3dProcessor(),
) : FloatAudioProcessor {

    private var currentSampleRate: Int = 0
    private var processCounter: Long = 0L

    override fun configure(sampleRate: Int, channelCount: Int) {
        this.currentSampleRate = sampleRate
        spatial.configure(sampleRate, channelCount)
        equalizer.configure(sampleRate, channelCount)
        transition.configure(sampleRate, channelCount)
        surround3d.configure(sampleRate, channelCount)
        clarity.configure(sampleRate, channelCount)
        loudness.configure(sampleRate, channelCount)
        fade.configure(sampleRate, channelCount)
        AudioBeatTelemetry.setSampleRate(sampleRate)
    }

    /** A new track has begun gaplessly on this sink; see [LoudnessProcessor.onStreamBoundary]. */
    fun onStreamBoundary() {
        loudness.onStreamBoundary()
    }

    override fun process(block: AudioBlock) {
        processFloat(block)
    }

    /**
     * Processes [block] in place. [blockStartUs] is the media timestamp of
     * its first frame (for media-time scheduled fades), or
     * [FadeGainProcessor.TIME_UNSET].
     *
     * @return true if any stage modified the samples — Clarity on, EQ
     *   shaping (preamp-only included), spatial, transition/echo, 3D
     *   Surround shaping, loudness
     *   gain/trim/limiting, or a fade gain other than unity. False means
     *   the block is still the decoder's exact values.
     */
    fun processFloat(block: AudioBlock, blockStartUs: Long = FadeGainProcessor.TIME_UNSET): Boolean {
        if (block.frameCount == 0) return false
        val speakerBypass = AppSettings.disableDspOnPhoneSpeaker.value &&
            AudioOutputStatus.current.value.isBuiltInSpeaker
        if (BitPerfectMode.isEffective()) {
            // Bit-Perfect: no gain envelope at all. Force the fade to unity
            // so a fade left over from before the mode was switched on can
            // never scale samples, and leave saved DSP choices intact.
            fade.snapTo(1f)
            // Park the room: a tail built before Bit-Perfect must not burst
            // back in when the mode lifts. Dirty-guarded, so this is free
            // once clean. The stored 3D settings are left intact.
            surround3d.flush()
            clarity.tapTelemetryOnly(block)
            return false
        }
        if (speakerBypass) {
            // DSP off on the phone speaker, but the fade envelope still
            // runs: pause/resume and crossfades must not click just
            // because the shaping stages are bypassed.
            surround3d.flush()
            clarity.tapTelemetryOnly(block)
            return fade.process(block, blockStartUs)
        }

        if (BuildConfig.DEBUG) {
            processCounter++
            if (processCounter == 1L || processCounter % 500L == 0L) {
                try {
                    val count = processCounter
                    val frames = block.frameCount
                    val sr = currentSampleRate
                    val spatialOn = spatial.enabled
                    val eqOn = equalizer.isEnabled
                    val transitionOn = transition.isFiltering
                    val surroundOn = surround3d.isShaping
                    val clarityOn = StudioMasterClarityController.enabled
                    Log.d(
                        TAG,
                        "process() #$count frames=$frames sr=$sr " +
                            "spatial=$spatialOn eq=$eqOn transition=$transitionOn " +
                            "surround3d=$surroundOn clarity=$clarityOn",
                    )
                } catch (_: Throwable) {
                }
            }
        }

        // 3D wins over plain widening: while Surround3d is shaping (its
        // ramp-out included) spatial is skipped entirely, so the image is
        // widened once, by the stage that also anchors the bass and centre.
        // The service already gates spatial.enabled on the 3D switch; this
        // gate additionally covers intensity 0 and the ramp-out tail, which
        // the switch alone cannot see.
        var modified = if (surround3d.isShaping) false else spatial.process(block)
        modified = equalizer.process(block) || modified
        modified = transition.process(block) || modified
        modified = surround3d.process(block) || modified
        modified = clarity.processFloat(block) || modified
        // Explicit engagement: the final limiter runs whenever any stage
        // upstream of it can raise peaks — EQ/preamp, spatial, transition
        // or echo overs, Clarity — not only when loudness itself has gain.
        loudness.engageLimiter =
            spatial.isShapingActive || equalizer.isShaping || transition.isShapingActive ||
                surround3d.isShaping || clarity.isActive
        modified = loudness.process(block) || modified
        modified = fade.process(block, blockStartUs) || modified
        return modified
    }

    @Suppress("DEPRECATION")
    override fun flush() {
        spatial.flush()
        equalizer.flush()
        transition.flush()
        surround3d.flush()
        clarity.flush()
        loudness.flush()
        fade.flush()
    }

    override fun reset() {
        processCounter = 0L
        spatial.reset()
        equalizer.reset()
        transition.reset()
        surround3d.reset()
        clarity.reset()
        loudness.reset()
        fade.reset()
    }

    companion object {
        private const val TAG = "DspChain"
    }
}
