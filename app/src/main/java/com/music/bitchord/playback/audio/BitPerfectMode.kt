package com.music.bitchord.playback.audio

import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.playback.AudioOutputStatus

/**
 * The single canonical definition of whether Bit-Perfect mode is in effect.
 *
 * Previously three variants existed (raw setting in `DspChain`,
 * mode-and-not-speaker-bypass in the service and sink, a UI variant), which
 * could disagree about whether DSP was bypassed. Everything — DSP chain,
 * service, sink, UI — must ask here.
 *
 * Effective means: the user enabled Bit-Perfect, and the phone-speaker DSP
 * bypass is not the thing already silencing the chain. On the speaker with
 * that bypass on, DSP is off either way, so behaviour is equivalent; the
 * distinction matters for volume/mixer/routing decisions, which only make
 * sense on an external route.
 */
object BitPerfectMode {

    fun isEffective(
        bitPerfectMode: Boolean = AppSettings.bitPerfectMode.value,
        disableDspOnPhoneSpeaker: Boolean = AppSettings.disableDspOnPhoneSpeaker.value,
        isBuiltInSpeaker: Boolean = AudioOutputStatus.current.value.isBuiltInSpeaker,
    ): Boolean = bitPerfectMode && !(disableDspOnPhoneSpeaker && isBuiltInSpeaker)
}
