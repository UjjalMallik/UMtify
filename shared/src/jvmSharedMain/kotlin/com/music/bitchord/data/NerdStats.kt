package com.music.bitchord.data

import com.music.bitchord.data.sources.SourceTrackKeys
import com.music.bitchord.data.sources.StreamFormat
import com.music.bitchord.data.settings.AudioQuality
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.ConcurrentHashMap

/**
 * Architectural provenance of audio pipeline telemetry statistics.
 */
enum class TelemetryProvenance {
    AUTHORITATIVE,
    MEASURED,
    DERIVED,
    UNKNOWN,
}

/**
 * What the audio decoder is actually being fed, for "stats for nerds".
 *
 * Every figure here is measured rather than inferred, and every label derived
 * from them — "High Quality", "Lossless", "Hi-Res Lossless" — is decided on
 * the measurements alone. Codec, sample rate, channel count and depth come
 * from the `Format` the audio renderer was configured with, topped up from the
 * stream's own header where its container left them blank; see
 * `PlaybackService.measure`. Bitrate is the one a container usually withholds,
 * so a lossless stream reports what its samples decode to and a lossy one
 * falls back to the bitrate of the stream the resolver genuinely chose for
 * that track. Anything the player hasn't reported stays null and is left out
 * of the display instead of being guessed at.
 *
 * [claimed] is the one figure here that is *not* measured, and is kept apart
 * from the rest for that reason: it is what a source said it was about to send.
 * Holding both is the point — a source promising 24-bit/192kHz while the
 * decoder reports 16-bit/48kHz is the single most likely way for a lossless
 * setting to be quietly doing nothing, and it is invisible unless the two
 * numbers are put side by side. See [downgraded].
 */
object NerdStats {

    class Snapshot(
        val mimeType: String?,
        val bitrateKbps: Int?,
        val sampleRateHz: Int?,
        val channels: Int?,
        /** From the decoder's PCM encoding, where it states one. */
        val bitDepth: Int? = null,
        /** What the source said it would serve, when it came from one that says. */
        val claimed: StreamFormat? = null,
        /** Authoritative source/provider that supplied this stream. */
        val sourceName: String? = null,
        /**
         * What the quality setting asked for when this stream was chosen.
         *
         * Recorded next to [sourceName] because the two together are the whole
         * answer to "did my Lossless switch do anything": an add-on that had no
         * copy of this track falls through to YouTube, and the codec line alone
         * cannot tell that from a route that never looked.
         *
         * Not shown on the stats pill any more — the pill has one line's width
         * and the source is the half a listener is reading for. Nothing here
         * decides that; see the badge's own comment in PlayerControls.
         */
        val requestedQuality: AudioQuality? = null,
        /**
         * The file's container where it says something the codec doesn't —
         * "DSF" or "DFF" for DSD, which reaches the decoder as plain PCM.
         */
        val container: String? = null,
        /** Provenance of the displayed source/encoded bitrate. */
        val bitrateProvenance: TelemetryProvenance = TelemetryProvenance.UNKNOWN,
        /** True PCM throughput (sampleRate * bitDepth * channels / 1000). Never conflated with encoded bitrate. */
        val pcmDataRateKbps: Int? = null,
        val trackTitle: String? = null,
        val trackArtist: String? = null,
        val locationUri: String? = null,
        val fileSizeBytes: Long? = null,
        /**
         * True while the compressed bitrate is still being resolved
         * (Content-Length not yet seen, live byte measurement not yet
         * steady) rather than genuinely unknowable. Display reads
         * "Measuring…" instead of "Unknown" only in this state.
         */
        val bitrateMeasuring: Boolean = false,
    ) {
        /**
         * Whether what arrived is measurably worse than what was promised.
         *
         * Only ever true when both figures are known — an absent measurement is
         * not evidence of a downgrade, and reporting one on that basis would
         * make the warning worthless the moment it fired on a container that
         * simply doesn't state its rate.
         */
        val downgraded: Boolean
            get() {
                val wantedRate = claimed?.sampleRateHz
                val wantedDepth = claimed?.bitDepth
                return (wantedRate != null && sampleRateHz != null && sampleRateHz < wantedRate) ||
                    (wantedDepth != null && bitDepth != null && bitDepth < wantedDepth)
            }

        /**
         * Whether the decoder is genuinely being fed a lossless codec — the
         * figure the Now Playing screen's "Lossless" badge is gated on, not
         * just what a source promised. [claimed] alone would let a source
         * that said "FLAC" and quietly served Opus still light the badge.
         *
         * Which is exactly what it did, because this was written as
         * `claimed?.isLossless == true || …` — the claim on its own, the very
         * thing the paragraph above says it must not be. Observed: an upgrade
         * to a Tidal FLAC was served, recorded as the declared format, and
         * then died on `ERROR_CODE_IO_BAD_HTTP_STATUS`; playback recovered
         * onto YouTube's Opus and the badge went on reading "Lossless" over
         * it, because the claim outlived the stream that made it.
         *
         * So the decoder gets the only word. The claim used to stand in
         * before the renderer had been configured, on the grounds that a
         * wrong answer there lasts a second rather than a song; it no longer
         * does. A second of a badge that turns out to be wrong is still a
         * badge that was wrong, [current] is nulled across a track change so
         * that gap shows nothing rather than the previous track's figures,
         * and "measured or not stated" is a rule that can be read off the
         * screen — "measured, except briefly, when it is whatever the module
         * said" is not.
         */
        val isLossless: Boolean
            // Codec truth alone, no bitrate floor: a quiet/sparse FLAC
            // legitimately compresses under 450 kbps, and gating on the
            // rate reclassified that genuine lossless stream as lossy
            // (badge, label and bit-depth row with it).
            get() = !isDolbyAtmos && isLosslessMime(mimeType)

        /** Dolby Atmos (E-AC-3 JOC or AC-4); deliberately distinct from lossless. */
        val isDolbyAtmos: Boolean
            get() = isDolbyAtmosMime(mimeType)

        /** Plain E-AC-3 (Dolby Digital Plus) — a bed, not Atmos. */
        val isDolbyDigitalPlus: Boolean
            get() = isDolbyDigitalPlusMime(mimeType)

        /**
         * Whether this is better than CD quality — the line Tidal, Qobuz and
         * Apple Music all draw it at: past 16-bit or past 48kHz, not merely
         * lossless. A 16-bit/44.1kHz FLAC is a bit-exact CD rip and gets
         * called "Lossless"; a 24-bit/96kHz one is "Hi-Res Lossless", because
         * calling both the same thing would flatten a distinction the
         * listener can plausibly hear.
         */
        val isHiRes: Boolean
            get() = isLossless && ((bitDepth ?: 0) > 16 || (sampleRateHz ?: 0) > 48_000)

        /**
         * Whether this is lossy, but at the top of what lossy gets — a 320kbps
         * AAC or MP3 from a module's HIGH tier, rather than YouTube's 160kbps
         * Opus.
         *
         * Worth naming on screen because it is the honest answer often enough
         * to matter: plenty of catalogues simply have no lossless copy of a
         * track, and a badge with only two states — "Lossless" or nothing —
         * makes a good stream and a mediocre one look identical. Not called
         * lossless anywhere, because it isn't.
         *
         * Decided on the bitrate rather than on which source served it: a
         * 256kbps stream is a 256kbps stream wherever it came from — and on
         * [bitrateKbps] rather than on [claimed], for the reason [isLossless]
         * gives at length. A module that offers a LOSSLESS tier and then
         * serves SoundCloud at 128kbps is the ordinary case here, not the
         * exotic one.
         */
        val isHiQuality: Boolean
            get() = !isLossless && (bitrateKbps ?: 0) >= HI_QUALITY_KBPS

        /**
         * Whether this is a medium quality stream (e.g. YouTube Opus ~160kbps, AAC 128-192kbps).
         * Sits strictly between low-quality (<= 80kbps) and high-quality (>= 256kbps).
         */
        val isMediumQuality: Boolean
            get() = !isLossless && (bitrateKbps ?: 0) in (LOW_QUALITY_MAX_KBPS + 1) until HI_QUALITY_KBPS

        /**
         * Whether this is a low quality stream (e.g. YouTube Opus 50-70kbps).
         */
        val isLowQuality: Boolean
            get() = !isLossless && (bitrateKbps ?: 0) in 1..LOW_QUALITY_MAX_KBPS

        /**
         * The encoded bitrate as the main Bitrate field / stats pill may
         * state it, or null when it is genuinely unknown. A lossless
         * stream's PCM data rate (1411 kbps for 16-bit/44.1 kHz) is
         * never the encoded bitrate: a FLAC's real compressed rate
         * (~1007 kbps) is, and when nobody measured it the honest
         * answer is Unknown, not the PCM figure dressed as bitrate.
         * Raw PCM/WAV is the one exception — there the encoded rate
         * really is the PCM throughput.
         */
        val encodedBitrateKbps: Int?
            get() {
                val kbps = bitrateKbps?.takeIf { it > 0 } ?: return null
                if (isLossless && !isRawPcm(mimeType) &&
                    isPcmRateKbps(kbps, bitDepth, sampleRateHz, channels ?: 2)
                ) {
                    return null
                }
                return kbps
            }

        /** Main-field Bit Depth: source depth only, never decoded PCM. */
        fun mainBitDepthText(): String = when {
            isLossless -> bitDepth?.let { "$it-bit" } ?: "Unknown"
            mimeType == null -> "Unknown"
            else -> "\u2014 (lossy)"
        }

        /**
         * Main-field PCM Data Rate: the uncompressed PCM throughput,
         * labelled as such, for lossless only. A lossy stream's decoded
         * PCM rate (e.g. 2822 kbps of 32-bit float) is internal
         * processing, not source quality, and shows as a dash here; it
         * belongs in the DECODER/DSP section only.
         */
        fun mainPcmDataRateText(): String {
            if (!isLossless) return "\u2014"
            val rate = pcmDataRateKbps?.takeIf { it > 0 }
                ?: pcmRateKbps(bitDepth, sampleRateHz, channels ?: 2)
            return rate?.let { "$it kbps (uncompressed PCM)" } ?: "Unknown"
        }

        /** Main-field Bitrate with provenance: measured, measuring, or Unknown. */
        fun mainBitrateText(): String {
            val kbps = encodedBitrateKbps
                ?: return if (bitrateMeasuring) "Measuring\u2026" else "Unknown"
            return if (bitrateProvenance == TelemetryProvenance.UNKNOWN) {
                "$kbps kbps (unverified)"
            } else {
                "$kbps kbps"
            }
        }
    }

    /** Uncompressed PCM throughput in kbps, or null when unstated. */
    fun pcmRateKbps(bitDepth: Int?, sampleRateHz: Int?, channels: Int = 2): Int? {
        val depth = bitDepth?.takeIf { it > 0 } ?: return null
        val rate = sampleRateHz?.takeIf { it > 0 } ?: return null
        val chans = channels.takeIf { it > 0 } ?: return null
        return (depth.toLong() * rate * chans / 1_000L).toInt().takeIf { it > 0 }
    }

    /** Whether [kbps] is the PCM rate for this depth/rate, not a measured compressed rate. */
    fun isPcmRateKbps(
        kbps: Int?,
        bitDepth: Int?,
        sampleRateHz: Int?,
        channels: Int = 2,
    ): Boolean {
        val value = kbps?.takeIf { it > 0 } ?: return false
        val pcm = pcmRateKbps(bitDepth, sampleRateHz, channels) ?: return false
        return kotlin.math.abs(value - pcm) <= maxOf(2, pcm / 100)
    }

    /**
     * Real compressed bitrate from a known file size and duration
     * (Content-Length / container size), or null when either is
     * unknown. This is a measurement of the actual file, unlike the
     * PCM rate it must never be confused with.
     */
    fun compressedKbpsFromSize(
        fileSizeBytes: Long?,
        durationMs: Long?,
        metadataBytes: Long = 0L,
    ): Int? {
        val total = fileSizeBytes?.takeIf { it > 0L } ?: return null
        val duration = durationMs?.takeIf { it > 0L } ?: return null
        // Embedded picture/metadata blocks are not audio; subtract them
        // when their size is actually known, never estimate them.
        val bytes = (total - metadataBytes.coerceAtLeast(0L)).takeIf { it > 0L }
            ?: return null
        // kbps = bytes*8 / (durationMs/1000) / 1000 = bytes*8/durationMs,
        // rounded to the nearest integer (the picker and the pill must
        // agree on 989, not 989 vs a double-truncated 988).
        return ((bytes * 8L + duration / 2L) / duration).toInt().takeIf { it > 0 }
    }

    /**
     * Total resource length from a `Content-Range` header value
     * (`bytes 0-1048575/19922944` -> 19922944), or null when the
     * header is absent, malformed, or states `*` for the total.
     * This is the only place the total survives a 206 range response:
     * its `Content-Length` is just the chunk that was asked for.
     */
    fun parseContentRangeTotal(headerValue: String?): Long? {
        val value = headerValue?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val total = value.substringAfterLast('/', missingDelimiterValue = "")
            .trim()
        if (total.isEmpty() || total == "*") return null
        return total.toLongOrNull()?.takeIf { it > 0L }
    }

    /**
     * Exact total byte size of the resource an HTTP open is reading,
     * from its response headers and the open's own geometry.
     *
     * Priority: `Content-Range` total (206), then `Content-Length`
     * reconciled with [position]/[returnedLength] — a 206 open-ended
     * read from mid-file reports only the remainder, while a 200 that
     * ignored the range reports the whole file and Media3 skips
     * [position] bytes, which is exactly the case where
     * `Content-Length > returnedLength`. A bounded request
     * ([requestedLength] set, e.g. one chunk or a DASH segment) with
     * no `Content-Range` states nothing about the total, so it
     * returns null rather than dressing the chunk up as the file.
     */
    fun totalBytesFromHttpHeaders(
        headers: Map<String, List<String>>,
        position: Long,
        returnedLength: Long,
        requestedLength: Long?,
    ): Long? {
        fun header(name: String): String? =
            headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }
                ?.value?.firstOrNull()
        parseContentRangeTotal(header("Content-Range"))?.let { return it }
        val contentLength = header("Content-Length")?.trim()?.toLongOrNull()
            ?.takeIf { it > 0L } ?: return null
        if (requestedLength != null && requestedLength > 0L) return null
        return when {
            position <= 0L -> contentLength
            // 200 ignoring the range: header is the whole file.
            returnedLength > 0L && contentLength > returnedLength -> contentLength
            // 206 remainder (or unknown returned length): add back the
            // offset the read started at.
            else -> position + contentLength
        }
    }

    /**
     * Live compressed bitrate from bytes actually read mapped to
     * *media* time buffered — never wall-clock download speed, which
     * on a fast connection is the network's rate, not the file's.
     * The slope between two samples (distinct bytes delivered,
     * buffered position) is bytes per media-millisecond; kbps is
     * that × 8. Null until the window is steady enough to mean
     * anything: at least [MIN_LIVE_MEDIA_MS] of media and
     * [MIN_LIVE_BYTES] of distinct bytes, so container headers and
     * a metadata probe at the end of the file cannot dominate it.
     */
    fun liveKbpsFromSlope(deltaBytes: Long, deltaBufferedMs: Long): Int? {
        if (deltaBytes < MIN_LIVE_BYTES || deltaBufferedMs < MIN_LIVE_MEDIA_MS) {
            return null
        }
        return ((deltaBytes * 8L + deltaBufferedMs / 2L) / deltaBufferedMs)
            .toInt().takeIf { it > 0 }
    }

    const val MIN_LIVE_BYTES: Long = 256L * 1024L
    const val MIN_LIVE_MEDIA_MS: Long = 5_000L

    /**
     * The kbps a format row may honestly display. An exact known
     * size over the track duration outranks a declared figure it
     * contradicts: a `320 kbps` label over a 2.4 MB / 2:40 file
     * (~128 kbps) is a fabrication, however it got there — a
     * hardcoded tier default, a provider's marketing number, or a
     * stale claim for another rendition. A declared figure within
     * [tolerancePercent] of the size-derived one stands (container
     * overhead and duration rounding explain small gaps); with no
     * exact size the declared figure stands as-is, and with neither
     * the answer is null — unknown, never a stamped default.
     */
    fun honestKbps(
        declaredKbps: Int?,
        exactSizeBytes: Long?,
        durationMs: Long?,
        tolerancePercent: Int = 10,
    ): Int? {
        val declared = declaredKbps?.takeIf { it > 0 }
        val fromSize = compressedKbpsFromSize(exactSizeBytes, durationMs)
            ?: return declared
        if (declared == null) return fromSize
        val gap = kotlin.math.abs(declared - fromSize)
        return if (gap * 100 <= fromSize * tolerancePercent) declared else fromSize
    }

    /**
     * How a source's stated depth/rate may be labelled next to the
     * decoder's measured ones. Once the header/decoder has verified
     * both, the claim is just source metadata; a mismatch is named
     * only when it actually disagrees; before any measurement it
     * stays an unverified claim.
     */
    fun sourceMetadataLabel(
        claimedBitDepth: Int?,
        claimedSampleRateHz: Int?,
        measuredBitDepth: Int?,
        measuredSampleRateHz: Int?,
    ): String {
        val depthChecked = claimedBitDepth == null || measuredBitDepth != null
        val rateChecked = claimedSampleRateHz == null || measuredSampleRateHz != null
        if (!depthChecked || !rateChecked) return "Source Claim (unverified)"
        val mismatch = (claimedBitDepth != null && measuredBitDepth != null &&
            claimedBitDepth != measuredBitDepth) ||
            (claimedSampleRateHz != null && measuredSampleRateHz != null &&
                claimedSampleRateHz != measuredSampleRateHz)
        return if (mismatch) "Source metadata (mismatch)" else "Source metadata"
    }

    /**
     * What the renderer's input mime type looks like when the bytes behind it
     * are bit-exact.
     *
     * `audio/raw` is here because that is how Media3 names PCM — a WAV stream
     * reaches the renderer as raw samples, not as `audio/wav`.
     */
    private val LOSSLESS_CODEC_SUFFIXES = listOf("flac", "alac", "raw")

    /**
     * Whether [mimeType] names a bit-exact codec.
     *
     * Exposed because the decoder's own verdict is also what decides whether a
     * track playing from the disk cache is worth hunting a better copy of — see
     * [QualityUpgrade.adoptUnresolved][com.music.bitchord.playback.QualityUpgrade.adoptUnresolved].
     * Reading [Snapshot.isLossless] there instead would mean trusting whichever
     * track the last [current] publish happened to describe, which after a
     * queue advance is the previous one.
     */
    fun isLosslessMime(mimeType: String?): Boolean =
        mimeType != null && (LOSSLESS_CODEC_SUFFIXES.any { mimeType.endsWith(it) } || mimeType.startsWith("audio/dsd"))

    /**
     * A rate of a megahertz or more, as DSD's are named: 2822400 -> "2.8224 MHz".
     * Null below that, where each caller keeps its own kHz wording. Exact
     * digits rather than one decimal place, since the DSD rates are all
     * multiples of 44.1 kHz and rounding them makes them unrecognisable.
     */
    fun megahertzLabel(hz: Int): String? =
        if (hz < 1_000_000) null
        else java.math.BigDecimal(hz).movePointLeft(6).stripTrailingZeros().toPlainString() + " MHz"

    /**
     * Whether [mimeType] carries Dolby Atmos objects: E-AC-3 JOC
     * (`audio/eac3-joc`) or AC-4 (`audio/ac4`). Plain `audio/eac3` is
     * Dolby Digital Plus and deliberately does *not* qualify — it used
     * to, which badged every DD+ bed as Atmos and held the spatializer
     * off for a mix with no object layer to protect.
     */
    fun isDolbyAtmosMime(mimeType: String?): Boolean =
        mimeType != null && (
            mimeType.endsWith("eac3-joc", ignoreCase = true) ||
                mimeType.endsWith("ec3-joc", ignoreCase = true) ||
                mimeType.endsWith("ac4", ignoreCase = true)
            )

    /** Whether [mimeType] is plain E-AC-3 (Dolby Digital Plus), not Atmos. */
    fun isDolbyDigitalPlusMime(mimeType: String?): Boolean =
        mimeType != null && !isDolbyAtmosMime(mimeType) &&
            (mimeType.endsWith("eac3", ignoreCase = true) ||
                mimeType.endsWith("ec-3", ignoreCase = true))

    fun isRawPcm(mimeType: String?): Boolean =
        mimeType != null && (mimeType == "audio/raw" || mimeType.endsWith("wav", ignoreCase = true) || mimeType == "audio/x-wav")

    /**
     * The upper bound in kbps for a low-bitrate / data-saver lossy stream.
     */
    const val LOW_QUALITY_MAX_KBPS = 80

    /**
     * The bitrate a lossy stream has to reach to be worth calling out.
     *
     * At 256 an Apple-style AAC counts and YouTube's Opus, which tops out
     * around 160, does not — which is the distinction the label exists to
     * draw.
     */
    const val HI_QUALITY_KBPS = 256

    fun codecLabel(mimeType: String?): String? {
        if (mimeType == null) return null
        return when {
            mimeType.endsWith("flac", ignoreCase = true) -> "FLAC"
            mimeType.endsWith("opus", ignoreCase = true) -> "Opus"
            mimeType.endsWith("mp4a-latm", ignoreCase = true) || mimeType.endsWith("aac", ignoreCase = true) -> "AAC"
            mimeType.endsWith("mpeg", ignoreCase = true) || mimeType.endsWith("mp3", ignoreCase = true) -> "MP3"
            mimeType.endsWith("alac", ignoreCase = true) -> "ALAC"
            mimeType.endsWith("raw", ignoreCase = true) -> "PCM"
            mimeType.startsWith("audio/dsd", ignoreCase = true) -> mimeType.substringAfter('/').uppercase()
            mimeType.endsWith("vorbis", ignoreCase = true) -> "Vorbis"
            mimeType.endsWith("eac3-joc", ignoreCase = true) -> "E-AC-3 JOC"
            mimeType.endsWith("ac4", ignoreCase = true) -> "AC-4"
            mimeType.endsWith("eac3", ignoreCase = true) ||
                mimeType.endsWith("ec-3", ignoreCase = true) -> "Dolby Digital Plus"
            mimeType.contains("/") -> mimeType.substringAfterLast("/").uppercase()
            else -> mimeType.uppercase()
        }
    }

    val current = MutableStateFlow<Snapshot?>(null)

    /**
     * YouTube video ids with a module lookup racing YouTube's own resolve
     * for the stream to actually play — see
     * [PlaybackService][com.music.bitchord.playback.PlaybackService]'s
     * resolving data source. Both start together and whichever answers first
     * plays; the module is the one still worth hearing about, because a
     * YouTube win only means the search continues under the music — so this
     * is what the UI shows "looking for a better copy" from. A track leaves
     * the set the moment its own lookup settles either way, never on a timer.
     */
    val racingLossless = MutableStateFlow<Set<String>>(emptySet())

    /**
     * When each id in [racingLossless] started racing, by
     * [System.currentTimeMillis]. The badge is a promise about a search that is
     * genuinely still running, and the one way that promise breaks is a search
     * that never reports back — a coroutine lost to a stalled socket, a source
     * that accepts the request and then answers nothing. A timestamp is what
     * lets [pruneExpiredLosslessRaces] end the badge on the user's own
     * `Stream search timeout` rather than on a completion that may never come.
     */
    private val racingSince = ConcurrentHashMap<String, Long>()

    fun onLosslessRaceStart(videoId: String) {
        // Upgrade lookups also run for read-ahead items, so two loader threads
        // can arrive here together. Assigning `value += videoId` is a
        // read/modify/write sequence: both threads can read the same old set and
        // the last assignment then erases the other track's marker. That left
        // the audible track upgrading in the background while Now Playing fell
        // through to its plain "High quality" label. StateFlow.update retries
        // the transform atomically when another writer wins that race.
        // First light wins: a retry re-lighting the badge must not
        // restart its clock, or pruneExpiredLosslessRaces can never
        // enforce the hard cap — each backed-off attempt bought
        // itself a fresh deadline and "Upgrading quality" outlived
        // every budget behind it.
        racingSince.putIfAbsent(videoId, System.currentTimeMillis())
        racingLossless.update { it + videoId }
    }

    /**
     * Restarts the badge clock for a race already lit — used when
     * the track becomes current (its Stage 2 cap restarts then, so
     * a badge lit during read-ahead must not be pruned mid-upgrade)
     * and on a manual upgrade request. Retry re-lights deliberately
     * do not call this: they spend from the original cap.
     */
    fun restartLosslessRaceClock(videoId: String) {
        if (videoId in racingLossless.value) {
            racingSince[videoId] = System.currentTimeMillis()
        }
    }

    fun onLosslessRaceEnd(videoId: String) {
        racingSince.remove(videoId)
        // Atomic for the same reason as start: completing one read-ahead lookup
        // must not discard a concurrently-started lookup for another track.
        racingLossless.update { it - videoId }
    }

    /**
     * One-line lossless upgrade status for the Audio Pipeline dialog:
     * "Searching lossless...", "Upgraded: Qobuz FLAC", or
     * "Fallback reason: <exact probe/audition/gate/timeout reason>".
     *
     * Failures on this path used to be silent — a track stayed on
     * JioSaavn AAC with nothing anywhere saying why. Keyed to the
     * track that produced it ([losslessUpgradeStatusFor]) so a status
     * can never leak onto the next track: writing for a new track
     * replaces it, and a track transition clears it.
     */
    val losslessUpgradeStatus = MutableStateFlow<String?>(null)

    @Volatile
    private var losslessUpgradeStatusOwner: String? = null

    fun setLosslessUpgradeStatus(mediaId: String, status: String) {
        losslessUpgradeStatusOwner = mediaId
        losslessUpgradeStatus.value = status
    }

    /** The status, but only while it still describes [mediaId]. */
    fun losslessUpgradeStatusFor(mediaId: String?): String? =
        if (mediaId != null && mediaId == losslessUpgradeStatusOwner) {
            losslessUpgradeStatus.value
        } else {
            null
        }

    /** Clears the status if it belongs to [mediaId] (or unconditionally). */
    fun clearLosslessUpgradeStatus(mediaId: String? = null) {
        if (mediaId == null || mediaId == losslessUpgradeStatusOwner) {
            losslessUpgradeStatusOwner = null
            losslessUpgradeStatus.value = null
            losslessProviderDiagnostics.value = emptyList()
            losslessProviderDiagnosticsOwner = null
        }
    }

    /**
     * Per-addon/extension/module outcome of the latest lossless search
     * for one track — "Qobuz: returned 16-bit", "Deezer: timeout",
     * "Lossless FLAC: error (...)" — so Audio Pipeline can show exactly
     * which enabled sources answered, which did not, and why a 24-bit
     * swap did or did not happen. Keyed to its track like the status
     * line above; a search for another track replaces it wholesale.
     */
    val losslessProviderDiagnostics = MutableStateFlow<List<String>>(emptyList())

    @Volatile
    private var losslessProviderDiagnosticsOwner: String? = null

    fun setLosslessProviderDiagnostics(mediaId: String, lines: List<String>) {
        losslessProviderDiagnosticsOwner = mediaId
        losslessProviderDiagnostics.value = lines
    }

    /** The diagnostics, but only while they still describe [mediaId]. */
    fun losslessProviderDiagnosticsFor(mediaId: String?): List<String> =
        if (mediaId != null && mediaId == losslessProviderDiagnosticsOwner) {
            losslessProviderDiagnostics.value
        } else {
            emptyList()
        }

    /** How long [videoId] has been showing "Upgrading quality", or null if it isn't. */
    fun losslessRaceAgeMs(videoId: String): Long? =
        racingSince[videoId]?.let { System.currentTimeMillis() - it }

    /**
     * Ends every race older than [maxAgeMs] — the hard ceiling behind the
     * badge.
     *
     * The upgrade coroutine bounds itself too, but a badge is also lit by the
     * resolver before that coroutine exists, and by read-ahead lookups for
     * tracks that may never become current. This is the guarantee that does not
     * depend on either: whatever is still in the set when its own timeout has
     * elapsed stops being reported, so "Upgrading quality" can never outlive
     * the configured `Stream search timeout`.
     */
    fun pruneExpiredLosslessRaces(maxAgeMs: Long) {
        if (racingLossless.value.isEmpty()) return
        val now = System.currentTimeMillis()
        val expired = racingSince.entries
            .filter { now - it.value >= maxAgeMs }
            .map { it.key }
        if (expired.isEmpty()) return
        expired.forEach(racingSince::remove)
        val gone = expired.toSet()
        racingLossless.update { it - gone }
        // The badge dying by prune must not leave "Searching
        // lossless..." standing in Audio Pipeline as if the search
        // were still running: name the timeout that ended it.
        val owner = losslessUpgradeStatusOwner
        val status = losslessUpgradeStatus.value
        if (owner != null && owner in gone && status != null &&
            !status.startsWith("Upgraded:") &&
            !status.startsWith("Fallback reason:")
        ) {
            losslessUpgradeStatus.value =
                "Fallback reason: lossless upgrade timed out after " +
                    "${maxAgeMs / 1000}s upgrade cap; " +
                    "staying on High quality"
        }
    }

    /**
     * Bitrate in kbps of the stream picked for each videoId.
     *
     * Keyed by track rather than kept as a single "last picked": the read-ahead
     * resolves the *next* track through the same code, so one loose value would
     * end up describing the wrong song.
     */
    private val picked = ConcurrentHashMap<String, Int>()

    /** As [picked], for the richer format a non-YouTube source can state. */
    private val declared = ConcurrentHashMap<String, StreamFormat>()

    /** Actual decoded stream parameters measured by [PlaybackService.measure], keyed by mediaId. */
    private val measured = ConcurrentHashMap<String, StreamFormat>()

    /** Authoritative source name that supplied the stream, keyed by media/track id. */
    private val sources = ConcurrentHashMap<String, String>()

    fun onStreamPicked(videoId: String, kbps: Int, source: String? = null) {
        if (kbps > 0) {
            // Enough for the queue in hand; this is a lookup, not a store.
            if (picked.size >= MAX_REMEMBERED) picked.clear()
            picked[videoId] = kbps
        }
        if (!source.isNullOrBlank()) {
            if (sources.size >= MAX_REMEMBERED) sources.clear()
            sources[videoId] = source
        }
    }

    /** Recorded as a source hands over a stream, keyed by that source's own track id. */
    fun onSourceStream(trackId: String?, format: StreamFormat, source: String? = null) {
        if (trackId.isNullOrBlank()) return
        if (declared.size >= MAX_REMEMBERED) declared.clear()
        declared[trackId] = format
        if (!source.isNullOrBlank()) {
            if (sources.size >= MAX_REMEMBERED) sources.clear()
            sources[trackId] = source
        }
    }

    fun recordSource(mediaId: String?, source: String?) {
        if (mediaId.isNullOrBlank() || source.isNullOrBlank()) return
        if (sources.size >= MAX_REMEMBERED) sources.clear()
        sources[mediaId] = source
    }

    fun exactSourceFor(mediaId: String?): String? = mediaId?.let { sources[it] }

    fun sourceFor(mediaId: String?): String? {
        val key = mediaId ?: return null
        return sources[key]
            ?: SourceTrackKeys.parse(key)?.second?.let { sources[it] }
    }

    fun pickedBitrateKbps(videoId: String?): Int? = videoId?.let { picked[it] }

    /**
     * Undoes [onSourceStream] for [trackId].
     *
     * For when a swap to a claimed-better stream doesn't pan out and the
     * player falls back to what it had — see
     * [PlaybackService][com.music.bitchord.playback.PlaybackService]'s
     * upgrade revert. Without this the claim from the abandoned stream keeps
     * describing the one that's actually playing, which is how a reverted
     * FLAC swap leaves the "Lossless" badge lit over plain Opus.
     */
    fun clearDeclared(trackId: String?) {
        if (trackId != null) {
            declared.remove(trackId)
            measured.remove(trackId)
            sources.remove(trackId)
        }
    }

    /**
     * Drops only the stale format claim, keeping the recorded
     * source name: publishNerdStats clearing a FLAC claim over
     * measured Opus must not delete the name the pill's ordered
     * candidate fallthrough still needs to judge.
     */
    fun clearDeclaredFormatOnly(trackId: String?) {
        if (trackId != null) {
            declared.remove(trackId)
            measured.remove(trackId)
        }
    }

    fun onMeasuredFormat(mediaId: String?, format: StreamFormat) {
        if (mediaId.isNullOrBlank()) return
        if (measured.size >= MAX_REMEMBERED) measured.clear()
        measured[mediaId] = format
    }

    fun measuredFormat(mediaId: String?): StreamFormat? {
        val key = mediaId ?: return null
        return measured[key]
            ?: SourceTrackKeys.parse(key)?.second?.let { measured[it] }
    }

    /**
     * @param mediaId the queue's id for the track, which for a source-backed
     *   one wraps the source's id — unwrapped here so callers don't each have
     *   to know the key format.
     */
    fun declaredFormat(mediaId: String?): StreamFormat? {
        val key = mediaId ?: return null
        return declared[key]
            ?: SourceTrackKeys.parse(key)?.second?.let { declared[it] }
    }

    fun onTrackTransition() {
        current.value = null
        measured.clear()
        // The next track has not been searched yet; the previous
        // track's upgrade verdict must not describe it.
        clearLosslessUpgradeStatus()
    }

    /**
     * Drops everything measured about the last player, because there isn't one
     * any more.
     *
     * All of this describes a stream that a particular player was reading, and
     * it is scoped to the *process* while the player it describes is scoped to
     * [PlaybackService][com.music.bitchord.playback.PlaybackService] — which the
     * app being closed destroys while leaving the process alive to be reused.
     * Nothing else clears it: [current] is nulled when the queue moves on, and
     * a service standing back up is not the queue moving on.
     *
     * Measured, with the process surviving throughout — one log buffer holds
     * both halves:
     *
     * ```
     *   15:12:11  upgraded to FLAC at 4759ms      ← last session
     *   ——— app closed, service destroyed ———
     *   15:13:38  AdEKgwUqPKI <- audio/opus       ← played from the cache
     * ```
     *
     * Between those two lines the Now Playing screen read "Lossless" over a
     * player that had not been handed a single byte, and the nerd stats sheet
     * read `audio/opus · 160 kbps (source said: FLAC)` afterwards. Both are the
     * same fact: [Snapshot.isLossless] falls back to [Snapshot.claimed] while
     * the decoder has not spoken, and the claim came from a stream that had
     * stopped existing a minute earlier.
     *
     * @see com.music.bitchord.playback.QualityUpgrade.forgetLastSession for the
     *   half of this that decides whether the track gets its lossless copy back
     *   rather than merely how it is labelled.
     */
    fun forgetLastSession() {
        current.value = null
        clearLosslessUpgradeStatus()
        racingLossless.value = emptySet()
        racingSince.clear()
        picked.clear()
        declared.clear()
        sources.clear()
        measured.clear()
    }

    private const val MAX_REMEMBERED = 64
}
