package com.music.bitchord.download

import android.util.Log
import com.music.bitchord.data.Http
import com.music.bitchord.data.LosslessAudioProvider
import com.music.bitchord.data.NerdStats
import com.music.bitchord.data.innertube.StreamResolver
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.durationMillis
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.sources.AddonSource
import com.music.bitchord.data.sources.JioSaavnSource
import com.music.bitchord.data.sources.SourceConfig
import com.music.bitchord.data.sources.SourceHealthTracker
import com.music.bitchord.data.sources.SourceKind
import com.music.bitchord.data.sources.SourceLabels
import com.music.bitchord.data.sources.SourceRegistry
import com.music.bitchord.data.sources.SourceResolver
import com.music.bitchord.data.sources.SourceStream
import com.music.bitchord.data.sources.StreamRequest
import com.music.bitchord.data.sources.TrackMatcher
import com.music.bitchord.extensions.ExtensionManager
import com.music.bitchord.playback.QualityUpgrade
import com.music.bitchord.playback.StreamByteTelemetry
import com.music.bitchord.playback.StreamChoice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import java.util.Locale
import java.util.concurrent.TimeUnit

data class DownloadFormatProgress(
    val formats: List<DownloadFormatOption>,
    val pendingProviders: List<String>,
    val isComplete: Boolean,
    /**
     * Per-addon/extension/module outcome lines for this resolve —
     * returned 24-bit / 16-bit / none / timeout / error — so a source
     * that did not contribute a row says why instead of silently
     * being absent from the sheet.
     */
    val providerDiagnostics: List<String> = emptyList(),
    /**
     * Soft-complete: usable formats are in and only the slow
     * unified addon/extension walk may still add rows. Batch
     * counting and its spinner settle on this instead of holding
     * every track hostage to the slowest provider; rows and
     * diagnostics keep streaming in afterwards, and the manifest
     * cache still waits for [isComplete] with clean diagnostics.
     * Monotonic within one resolve: once true it never goes back.
     */
    val isSettled: Boolean = false,
)

object DownloadFormatResolver {

    private const val DEFAULT_UA = LosslessAudioProvider.BROWSER_USER_AGENT

    /**
     * Resolved manifests, reused for [FormatManifestCache.TTL_MS] so
     * reopening a sheet (or a batch overlapping a just-priced track)
     * renders instantly instead of re-running every provider.
     */
    private val manifestCache = FormatManifestCache()

    /** Caps concurrent lossless size probes across all tracks/sheets. */
    private val probeSemaphore = Semaphore(4)

    /**
     * One shared probe client (derived from [Http.client], so connection
     * pool and dispatcher are reused) instead of a fresh builder per probe.
     */
    private val probeClient: okhttp3.OkHttpClient by lazy {
        // Guarded like playback/downloads: a size probe is a fetch
        // of a provider-returned URL, redirect hops included.
        com.music.bitchord.extensions.SafeNet.guardedClient(
            Http.client.newBuilder()
                .connectTimeout(1500, TimeUnit.MILLISECONDS)
                .readTimeout(1500, TimeUnit.MILLISECONDS)
                .build(),
            exemptHost =
                com.music.bitchord.data.sources.SourceRegistry::isUserConfiguredMediaHost,
        )
    }

    /** Cheap fingerprint of the enabled download providers for cache keys. */
    private fun providerFingerprint(): String {
        val sources = SourceRegistry.configs.value
            .filter { it.isDownloadEnabled }
            .sortedBy { it.id }
            .joinToString(";") { "${it.kind}:${it.id}:${it.baseUrl.hashCode()}" }
        val extensions = (ExtensionManager.activeDownloadExtensions().map { "dl:${it.id}" } +
            ExtensionManager.activeAudioExtensions().map { "au:${it.id}" })
            .sorted()
            .joinToString(";")
        return "$sources#$extensions"
    }

    private fun cacheKeyFor(song: Song, allowAtmos: Boolean): String =
        FormatManifestCache.key(
            videoId = song.videoId,
            title = song.title,
            artist = song.artist,
            allowAtmos = allowAtmos,
            providerFingerprint = providerFingerprint(),
        )

    /**
     * Synchronously returns a still-valid cached manifest for [song], if
     * any, so sheets can seed their first frame without a loading state.
     * Deduped like every other snapshot: a manifest cached before a
     * dedupe rule landed must not seed the sheet with twin rows the
     * flow's first emission would collapse anyway.
     */
    fun peekCachedFormats(song: Song): List<DownloadFormatOption>? =
        manifestCache.get(cacheKeyFor(song, AppSettings.dolbyAtmos.value))
            ?.let { dedupeDownloadOptions(it) }

    /** Drops the cached manifest for [song] (e.g. after a failed download). */
    fun invalidateCachedFormats(song: Song) {
        manifestCache.invalidate(cacheKeyFor(song, AppSettings.dolbyAtmos.value))
    }

    fun clearFormatCache() {
        manifestCache.clear()
    }

    /** Dead signed URL must not be re-seeded from a cached manifest. */
    fun invalidateManifestsContaining(url: String) {
        manifestCache.invalidateContaining(url)
    }

    private fun providerSlug(raw: String): String =
        canonicalProviderName(raw).replace(Regex("""[^a-z0-9]+"""), "_").trim('_').ifBlank { "src" }

    /**
     * A provider label as identity, not as display: parentheticals,
     * truncation ellipses and trailing punctuation stripped, case
     * and whitespace normalised. The two hooks of one extension
     * label the identical FLAC "Lossless FLAC", "Lossless FLAC
     * (Qobuz)" and — past the 40-char provider cap — "Lossless FLA…"
     * in turn, and each spelling used to mint its own row.
     */
    internal fun canonicalProviderName(raw: String): String = raw
        .lowercase(Locale.ROOT)
        .replace(Regex("""\([^)]*\)"""), " ")
        .replace("…", " ")
        .replace(Regex("""\.{3,}"""), " ")
        .replace(Regex("""[^a-z0-9]+"""), " ")
        .trim()
        .replace(Regex("""\s+"""), " ")

    /**
     * Provider identity with leading format words stripped:
     * "Lossless FLAC \u00b7 JioSaavn" and "JioSaavn" are the same
     * provider — one hook labels its AAC row with the format it
     * was asked for, the built-in row with the provider alone,
     * and the sheet listed the identical 320 kbps / ~8.0 MB
     * stream twice. A label that is only format words
     * ("Lossless FLAC", "FLAC \u00b7 16-bit") has no identity left
     * and is generic. Distinct providers keep distinct
     * identities ("Lossless FLAC \u00b7 NetEase" vs "\u00b7 Qobuz").
     */
    internal fun providerIdentity(raw: String?): String {
        val tokens = canonicalProviderName(raw ?: "source")
            .split(" ")
            .filter { it.isNotBlank() }
            .toMutableList()
        val formatWords = setOf(
            "lossless", "flac", "alac", "wav", "hi", "res", "hires",
            "m4a", "aac", "mp3", "opus", "high", "quality",
            "16", "24", "bit", "khz", "hz",
        )
        while (tokens.isNotEmpty() &&
            (tokens.first() in formatWords || tokens.first().all { it.isDigit() })
        ) {
            tokens.removeAt(0)
        }
        return tokens.joinToString(" ")
    }

    /** Same provider, allowing one label to be a truncation of the other. */
    private fun sameProvider(a: String?, b: String?): Boolean {
        val ca = providerIdentity(a)
        val cb = providerIdentity(b)
        if (ca.isNotBlank() && cb.isNotBlank()) {
            if (ca == cb) return true
            val (short, long) = if (ca.length <= cb.length) ca to cb else cb to ca
            // A truncated identity is a prefix of the full one;
            // require enough of it to be unambiguous ("jiosa"
            // yes, "ji" no).
            return short.length >= 5 && long.startsWith(short)
        }
        // A label with no identity left ("Lossless FLAC" is a
        // provider name in its own right, distinct from Qobuz)
        // compares by its full canonical label, truncation
        // included: "Lossless FLA\u2026" is "Lossless FLAC".
        val na = canonicalProviderName(a ?: "source")
        val nb = canonicalProviderName(b ?: "source")
        if (na == nb) return true
        val (short, long) = if (na.length <= nb.length) na to nb else nb to na
        return short.length >= 6 && long.startsWith(short)
    }

    /** Codec family: m4a/mp4a rows and aac rows are one rendition. */
    internal fun codecFamily(codec: String): String {
        val c = codec.lowercase(Locale.ROOT)
        return when {
            c.contains("mp4a") || c == "m4a" || c == "mp4" || c.contains("aac") -> "aac"
            c.contains("flac") -> "flac"
            c.contains("alac") -> "alac"
            c.contains("opus") -> "opus"
            c.contains("mpeg") || c == "mp3" -> "mp3"
            else -> c
        }
    }

    /** Bitrate identity bucket: estimates and probed figures of one file land together. */
    private fun bitrateBucket(kbps: Int?): Long =
        if (kbps == null || kbps <= 0) 0L else Math.round(kbps / 25.0)

    /** Size identity bucket, rounded to 0.1 MB as the sheet displays it. */
    private fun sizeBucket(bytes: Long?): Long =
        if (bytes == null || bytes <= 0L) 0L else Math.round(bytes / 104_857.6)

    /**
     * Identity of a row as the listener sees it: same source, codec,
     * bit depth, sample rate, rounded bitrate and rounded size is
     * the same row twice, however different the signed URLs behind
     * them are. Exact size/bitrate in the key let identical-looking
     * "Lossless FLAC · 44.1 kHz · 1009 kbps · 38.0 MB" rows list
     * twice when one hook's estimate differed by a few bytes/kbps
     * from the other's probed figure.
     */
    internal fun downloadOptionKey(option: DownloadFormatOption): String =
        listOf(
            // Provider identity, not just the source/extension
            // name: NetEase and Qobuz rows inside one extension
            // are distinct providers and must not share a key.
            providerSlug(
                providerIdentity(
                    option.displaySourceName ?: option.sourceName,
                ).ifBlank { option.sourceName ?: "source" },
            ),
            option.codec.lowercase(Locale.ROOT),
            (option.bitDepth ?: 0).toString(),
            (option.sampleRateHz ?: 0).toString(),
            bitrateBucket(option.bitrateKbps).toString(),
            sizeBucket(option.sizeBytes).toString(),
            option.isDolbyAtmos.toString(),
        ).joinToString("|")

    /**
     * Whether two rows are the same rendition listed twice, with
     * tolerances a bucket key cannot express: provider labels that
     * truncate each other, bitrates within a couple of percent,
     * measured sizes within 0.1 MB or a percent, and an estimated
     * size within 6% of its probed twin — see [sizeToleranceBytes].
     */
    /**
     * A label that names a format, not a provider — "FLAC · 16-bit",
     * "FLAC", "16-bit FLAC". Such a row is some provider's file
     * wearing its codec as a name; when a named provider lists the
     * identical rendition, they are one row, not two choices.
     */
    internal fun isGenericFormatLabel(name: String?): Boolean {
        val c = canonicalProviderName(name ?: return false)
        // "Lossless FLAC" is deliberately not generic: it is a
        // provider's own name, distinct from Qobuz. Only a label
        // that is purely a format description is generic.
        return c in setOf("flac", "alac", "wav", "lossless", "source") ||
            Regex("""^(flac|alac|wav) \d+ bit( \d+( \d+)? khz)?$""").matches(c) ||
            Regex("""^(flac|alac|wav) \d+( \d+)? khz$""").matches(c) ||
            Regex("""^\d+ bit (flac|alac|wav)$""").matches(c)
    }

    /**
     * The uncompressed PCM rate a lossless row sometimes reports
     * instead of its file's real compressed bitrate:
     * `sampleRate × bitDepth × 2 channels / 1000` — 1411 kbps for
     * 16-bit/44.1kHz, 1536 for 16-bit/48kHz. Qobuz's row carries
     * it (it is the rate the samples decode to); the generic
     * `FLAC · 16-bit` twin of the identical file carries the
     * compressed 925/941 kbps the size probe measured. Null when
     * depth/rate are unstated.
     */
    internal fun pcmRateKbps(option: DownloadFormatOption): Int? {
        val depth = option.bitDepth ?: return null
        val rate = option.sampleRateHz ?: return null
        if (depth <= 0 || rate <= 0) return null
        return (depth.toLong() * rate * 2L / 1000L).toInt().takeIf { it > 0 }
    }

    /** Whether [option]'s stated bitrate is the PCM rate, not a measured one. */
    internal fun reportsPcmRate(option: DownloadFormatOption): Boolean {
        val kbps = option.bitrateKbps ?: return false
        val pcm = pcmRateKbps(option) ?: return false
        return kotlin.math.abs(kbps - pcm) <= maxOf(2, pcm / 100)
    }

    /**
     * Whether [a] and [b] are the PCM-rate/compressed-rate twins of
     * one file: same codec/depth/rate (checked by the caller), one
     * reporting the uncompressed PCM rate and the other a plausible
     * compressed rate below it, at the same size. The identical
     * size is load-bearing — it is what proves one file rather
     * than two renditions that happen to share a tier, so both
     * sizes must be known and agree within the usual tolerance.
     * Without this, the bitrate-tolerance check below read
     * 1411 vs 925 kbps as two different rows and the sheet listed
     * the playing 16-bit FLAC twice at 28.9 MB.
     */
    internal fun isPcmRateTwin(
        a: DownloadFormatOption,
        b: DownloadFormatOption,
    ): Boolean {
        val (pcmRow, compressedRow) = when {
            reportsPcmRate(a) && !reportsPcmRate(b) -> a to b
            reportsPcmRate(b) && !reportsPcmRate(a) -> b to a
            else -> return false
        }
        val compressedKbps = compressedRow.bitrateKbps ?: return false
        val pcmKbps = pcmRateKbps(pcmRow) ?: return false
        // The identical size below is the proof these are one
        // file; a quiet FLAC legitimately compresses under
        // 450 kbps, so no bitrate floor may veto the twin.
        if (compressedKbps <= 0 || compressedKbps >= pcmKbps) return false
        val sizeA = a.sizeBytes ?: return false
        val sizeB = b.sizeBytes ?: return false
        if (sizeA <= 0L || sizeB <= 0L) return false
        return kotlin.math.abs(sizeA - sizeB) <=
            maxOf(104_858L, maxOf(sizeA, sizeB) / 100)
    }

    /**
     * Whether [a] and [b] are one lossless file wearing two
     * sample-rate labels: same codec family and bit depth (checked
     * by the caller), different stated rates — or one rate stated
     * and the other unstated — and, load-bearing, both sizes known
     * and agreeing, with bitrates agreeing or related as the two
     * rates' PCM rates. Identical size and bitrate at one bit
     * depth cannot be two renditions (a real 96 kHz file is
     * roughly twice the 48 kHz one); it is one file whose rate
     * one hook stated (96 kHz, matching the playing header) and
     * the other defaulted (48 kHz) or never stated at all (the
     * Qobuz audio/download hooks listing the identical file at
     * 48 kHz and with no rate). Distinct providers never reach
     * here — [isDuplicateDownloadOption]'s source gate runs
     * first — so Qobuz vs Lossless FLAC vs Deezer rows stay.
     */
    internal fun isSampleRateTwin(
        a: DownloadFormatOption,
        b: DownloadFormatOption,
    ): Boolean {
        if (!a.isLossless || !b.isLossless) return false
        val rateA = a.sampleRateHz?.takeIf { it > 0 }
        val rateB = b.sampleRateHz?.takeIf { it > 0 }
        // Both unstated is plain rate equality, which the caller
        // already accepts without twin proof; equal stated rates
        // are likewise not a twin relationship.
        if (rateA == null && rateB == null) return false
        if (rateA != null && rateA == rateB) return false
        if ((rateA == null || rateB == null) &&
            a.isEstimatedSize && b.isEstimatedSize
        ) {
            // One unstated rate is weaker evidence than two stated
            // ones, and two estimated sizes prove nothing on their
            // own: both are duration times the same kbps, so they
            // agree by construction. At least one size must be a
            // probed/stated figure; the dedupe re-run after a size
            // probe lands then collapses the pair.
            return false
        }
        val sizeA = a.sizeBytes ?: return false
        val sizeB = b.sizeBytes ?: return false
        if (sizeA <= 0L || sizeB <= 0L) return false
        if (kotlin.math.abs(sizeA - sizeB) >
            maxOf(104_858L, maxOf(sizeA, sizeB) / 100)
        ) {
            return false
        }
        val kbpsA = a.bitrateKbps ?: return false
        val kbpsB = b.bitrateKbps ?: return false
        if (kbpsA <= 0 || kbpsB <= 0) return false
        if (kotlin.math.abs(kbpsA - kbpsB) <=
            maxOf(16, maxOf(kbpsA, kbpsB) / 50)
        ) {
            return true
        }
        // Both rows reporting their own label's PCM rate
        // (4608 kbps at 24/96 vs 2304 at 24/48) for the same bytes.
        return reportsPcmRate(a) && reportsPcmRate(b)
    }

    /**
     * The one cross-source collapse exception (2026-12-26): two
     * distinct extensions returning the identical lossy file from
     * the same upstream host under the same rendered label — the
     * duplicate "JioSaavn (Ext)" AAC rows from Lossless FLAC and
     * Ima-flow, whose extension identity is deliberately erased
     * from the label so a lossy row never reads "Lossless FLAC".
     * Lossy-only, known-lossy codec, same display label, same
     * host, and positive kbps/size on both sides (the caller's
     * field tolerances then judge agreement); lossless rows from
     * distinct providers never collapse, whatever they share.
     */
    internal fun isCrossSourceLossyTwin(
        a: DownloadFormatOption,
        b: DownloadFormatOption,
    ): Boolean {
        if (a.isLossless || b.isLossless) return false
        if (a.isDolbyAtmos || b.isDolbyAtmos) return false
        val familyA = codecFamily(a.codec)
        if (familyA != codecFamily(b.codec)) return false
        if (familyA !in setOf("aac", "mp3", "opus", "vorbis")) return false
        val labelA = a.displaySourceName ?: return false
        val labelB = b.displaySourceName ?: return false
        if (labelA != labelB) return false
        if (isGenericFormatLabel(labelA) ||
            labelA == "Extension" || labelA == "Unknown"
        ) {
            return false
        }
        val hostA = a.streamUrl.toHttpUrlOrNull()?.host ?: return false
        val hostB = b.streamUrl.toHttpUrlOrNull()?.host ?: return false
        if (hostA != hostB) return false
        if ((a.bitrateKbps ?: 0) <= 0 || (b.bitrateKbps ?: 0) <= 0) {
            return false
        }
        if ((a.sizeBytes ?: 0L) <= 0L || (b.sizeBytes ?: 0L) <= 0L) {
            return false
        }
        return true
    }

    /**
     * Cross-extension lossless twin (2027-01-01): "Lossless FLAC ·
     * Qobuz", plain "Qobuz" and a generic "FLAC · 24-bit · 96 kHz"
     * row can be one file listed three times by two extensions and
     * the active stream. Collapse only on same-file proof: same
     * upstream identity (or one generic label), same codec family,
     * stated-equal bit depth and sample rate, kbps within tolerance
     * (or unstated on both sides) and sizes within measured
     * tolerance. Two estimated sizes from the same upstream
     * provider identity at identical depth/rate/size are the
     * same catalogue file listed by two extensions (device
     * 2027-01-01: "Lossless FLAC · Qobuz" and "Qobuz" both
     * ~95.0 MB 24-bit/96 kHz, kbps unstated on both, listed
     * twice because both sizes were estimates). A generic
     * label still needs measured proof. Distinct named
     * providers (NetEase vs Qobuz) never pass identity.
     */
    internal fun isCrossSourceLosslessTwin(
        a: DownloadFormatOption,
        b: DownloadFormatOption,
    ): Boolean {
        if (!a.isLossless || !b.isLossless) return false
        if (a.isDolbyAtmos != b.isDolbyAtmos) return false
        val family = codecFamily(a.codec)
        if (family != codecFamily(b.codec)) return false
        if (family !in setOf("flac", "alac", "wav")) return false
        val genericA = isGenericFormatLabel(a.sourceName) ||
            isGenericFormatLabel(a.displaySourceName)
        val genericB = isGenericFormatLabel(b.sourceName) ||
            isGenericFormatLabel(b.displaySourceName)
        if (!sameProvider(a.displaySourceName ?: a.sourceName,
                b.displaySourceName ?: b.sourceName) &&
            genericA == genericB
        ) {
            return false
        }
        val depthA = a.bitDepth ?: return false
        if (depthA <= 0 || depthA != b.bitDepth) return false
        val rateA = a.sampleRateHz ?: return false
        if (rateA <= 0 || rateA != b.sampleRateHz) return false
        val kbpsA = a.bitrateKbps ?: 0
        val kbpsB = b.bitrateKbps ?: 0
        if ((kbpsA <= 0) != (kbpsB <= 0)) return false
        if (kbpsA > 0 &&
            kotlin.math.abs(kbpsA - kbpsB) > maxOf(16, maxOf(kbpsA, kbpsB) / 50) &&
            !isPcmRateTwin(a, b)
        ) {
            return false
        }
        val sizeA = a.sizeBytes ?: return false
        val sizeB = b.sizeBytes ?: return false
        if (sizeA <= 0L || sizeB <= 0L) return false
        if (kotlin.math.abs(sizeA - sizeB) >
            maxOf(104_858L, maxOf(sizeA, sizeB) / 100)
        ) {
            return false
        }
        val sameUrl = a.streamUrl.isNotBlank() && a.streamUrl == b.streamUrl
        if (genericA != genericB) {
            // A generic label carries no provider evidence at all:
            // both sizes measured, or the identical URL.
            return sameUrl || (!a.isEstimatedSize && !b.isEstimatedSize)
        }
        // Same provider identity (checked above) with equal
        // depth/rate/size: estimated on both sides still
        // collapses; the survivor keeps the plain provider
        // label via the merge ranking.
        return true
    }

    private fun exactlyOneUnstatedRate(
        a: DownloadFormatOption,
        b: DownloadFormatOption,
    ): Boolean =
        ((a.sampleRateHz ?: 0) <= 0) != ((b.sampleRateHz ?: 0) <= 0)

    /**
     * How far apart two rows' sizes may be and still describe one
     * file. Two measured sizes must agree tightly (0.1 MB or 1%):
     * a bigger gap between two probed figures is a different
     * rendition. An estimated size is only nominal kbps times
     * duration, so against the same file's measured size it drifts
     * by the kbps label's own rounding plus any duration slack —
     * the built-in JioSaavn row's ~7.4 MB estimate (320 kbps) for
     * the file its extension twin measured at 329 kbps / 7.7 MB
     * sat 4% apart and the sheet listed one stream twice. When
     * either side is estimated the tolerance widens to 6%, which
     * still cannot reach a genuinely different rendition (160 vs
     * 320 kbps is a 50% size gap, and the kbps band above has
     * already refused it). Lossy rows earn the widened tolerance
     * only from the exact same host: same provider label and
     * near-equal figures from different hosts may be different
     * files, so they keep the measured tolerance. Lossless rows
     * reaching here have already passed the source gate (same
     * source, same provider, or a generic twin proof), so a
     * mirror host does not veto them. The PCM/sample-rate twin
     * proofs keep the tight tolerance: there the identical size
     * is itself the evidence, and an estimate is weaker evidence.
     */
    private fun sizeToleranceBytes(
        a: DownloadFormatOption,
        b: DownloadFormatOption,
        sizeA: Long,
        sizeB: Long,
    ): Long {
        val maxSize = maxOf(sizeA, sizeB)
        val measured = maxOf(104_858L, maxSize / 100)
        if (!a.isEstimatedSize && !b.isEstimatedSize) return measured
        if (!a.isLossless && !b.isLossless) {
            val hostA = a.streamUrl.toHttpUrlOrNull()?.host
                ?: return measured
            val hostB = b.streamUrl.toHttpUrlOrNull()?.host
                ?: return measured
            if (hostA != hostB) return measured
        }
        return maxOf(measured, maxSize * 6 / 100)
    }

    internal fun isDuplicateDownloadOption(
        a: DownloadFormatOption,
        b: DownloadFormatOption,
    ): Boolean {
        // Identity: the stable source id when both rows carry one
        // (one extension's hooks label themselves differently for
        // the same file). Distinct enabled sources are NEVER twins
        // — not for an identical stream URL, not for a generic
        // format label: Lossless FLAC, Deezer, Qobuz and a JS
        // module each keep their own row even when two of them
        // return the same CDN file.
        // Distinct named providers never collapse, even inside
        // one extension (same source id): a NetEase FLAC and a
        // Qobuz FLAC from the same extension are two choices.
        // Only exact same-provider twins collapse below; a
        // generic/format-only label has no provider identity
        // and does not trigger this gate.
        val identityA = providerIdentity(a.displaySourceName ?: a.sourceName)
        val identityB = providerIdentity(b.displaySourceName ?: b.sourceName)
        if (identityA.isNotBlank() && identityB.isNotBlank() &&
            !sameProvider(a.displaySourceName ?: a.sourceName,
                b.displaySourceName ?: b.sourceName)
        ) {
            return false
        }
        val sameSourceId = a.sourceConfigId != null &&
            a.sourceConfigId == b.sourceConfigId
        val distinctSourceIds = a.sourceConfigId != null &&
            b.sourceConfigId != null && a.sourceConfigId != b.sourceConfigId
        // Sole exception: the identical lossy file from the same
        // upstream host under the same rendered label (see
        // isCrossSourceLossyTwin). Lossless distinct providers
        // still never collapse.
        val crossSourceTwin = distinctSourceIds &&
            (isCrossSourceLossyTwin(a, b) || isCrossSourceLosslessTwin(a, b))
        if (distinctSourceIds && !crossSourceTwin) return false
        val sameStreamUrl = a.streamUrl.isNotBlank() &&
            a.streamUrl == b.streamUrl
        val genericVsNamed = isGenericFormatLabel(a.sourceName) !=
            isGenericFormatLabel(b.sourceName)
        if (!sameSourceId && !crossSourceTwin) {
            // Without a shared id, collapse needs provider identity
            // (same upstream label) — or a generic-labelled row
            // (the active stream wearing its codec as a name)
            // against a named row with file-identity proof: the
            // identical URL, or identical size with a PCM-rate /
            // sample-rate twin relationship. A generic label alone
            // never collapses a distinct provider's row. Exact
            // size/kbps agreement is proof only when at least one
            // side measured it: two estimates agree by construction
            // (duration times the same kbps), the same measured-
            // proof rule isCrossSourceLosslessTwin enforces for
            // generic labels on the distinct-id path — a null-id
            // generic row (the active stream) must not slip past it.
            val genericTwinProof = genericVsNamed && (
                sameStreamUrl || isPcmRateTwin(a, b) ||
                    isSampleRateTwin(a, b) ||
                    ((a.sizeBytes ?: 0L) > 0L &&
                        a.sizeBytes == b.sizeBytes &&
                        (a.bitrateKbps ?: 0) > 0 &&
                        a.bitrateKbps == b.bitrateKbps &&
                        (!a.isEstimatedSize || !b.isEstimatedSize))
                )
            if (!sameProvider(a.displaySourceName, b.displaySourceName) &&
                !genericTwinProof
            ) {
                return false
            }
        }
        if (codecFamily(a.codec) != codecFamily(b.codec)) return false
        if ((a.bitDepth ?: 0) != (b.bitDepth ?: 0)) return false
        // Same file, two sample-rate labels (Ganaraya's NetEase
        // 24-bit row listed at both 96 kHz and 48 kHz, identical
        // 44.0 MB / 2753 kbps; Qobuz's identical row at 48 kHz
        // and with no rate stated): one hook stated the real
        // rate, the other a default or nothing. Rate equality
        // alone kept both rows.
        if ((a.sampleRateHz ?: 0) != (b.sampleRateHz ?: 0) &&
            !isSampleRateTwin(a, b) &&
            // Lossy ext-vs-built-in twin: extension states 44.1 kHz,
            // built-in states nothing. Unstated is unknown, not a
            // different rate, when provider/codec match and the
            // kbps/size tolerances below prove the same file.
            !(exactlyOneUnstatedRate(a, b) && !a.isLossless &&
                !b.isLossless && sameProvider(a.displaySourceName, b.displaySourceName))
        ) {
            return false
        }
        if (a.isDolbyAtmos != b.isDolbyAtmos) return false
        val kbpsA = a.bitrateKbps ?: 0
        val kbpsB = b.bitrateKbps ?: 0
        if (kbpsA > 0 && kbpsB > 0 &&
            kotlin.math.abs(kbpsA - kbpsB) > maxOf(16, maxOf(kbpsA, kbpsB) / 50) &&
            // …unless the gap is exactly PCM rate vs compressed
            // rate for the identical file (1411 vs 925 kbps at the
            // same 28.9 MB), which is one row described two ways.
            !isPcmRateTwin(a, b) && !isSampleRateTwin(a, b)
        ) {
            return false
        }
        val sizeA = a.sizeBytes ?: 0L
        val sizeB = b.sizeBytes ?: 0L
        if (sizeA > 0L && sizeB > 0L &&
            kotlin.math.abs(sizeA - sizeB) >
            sizeToleranceBytes(a, b, sizeA, sizeB)
        ) {
            return false
        }
        return true
    }

    /**
     * One clean row from two descriptions of the same file: the
     * named provider's row is the survivor (its label, stream URL,
     * headers and source id are the download that actually runs),
     * but a PCM-rate bitrate on it is replaced by the twin's real
     * compressed bitrate, and an estimated size (with the kbps
     * measured from it) by the twin's probed figures. Keeping
     * the Qobuz row verbatim listed
     * `1411 kbps` for a file the sheet itself measured at
     * 925 kbps; keeping the generic row lost the provider name.
     */
    internal fun mergeDuplicateOptions(
        a: DownloadFormatOption,
        b: DownloadFormatOption,
    ): DownloadFormatOption {
        // A plain provider label ("JioSaavn") beats a
        // format-prefixed one ("Lossless FLAC \u00b7 JioSaavn")
        // describing the same stream: the survivor's label and
        // URL are what the sheet shows and downloads.
        fun plainLabel(option: DownloadFormatOption): Boolean =
            providerIdentity(option.sourceName).isNotBlank() &&
                providerIdentity(option.sourceName) ==
                canonicalProviderName(option.sourceName ?: "")
        val base = when {
            // Built-in row beats its "(Ext)" twin of the same file.
            a.displaySourceName?.contains("(Ext)") == true &&
                b.displaySourceName?.contains("(Ext)") != true -> b
            b.displaySourceName?.contains("(Ext)") == true &&
                a.displaySourceName?.contains("(Ext)") != true -> a
            isGenericFormatLabel(a.sourceName) &&
                !isGenericFormatLabel(b.sourceName) -> b
            isGenericFormatLabel(b.sourceName) &&
                !isGenericFormatLabel(a.sourceName) -> a
            plainLabel(a) && !plainLabel(b) -> a
            plainLabel(b) && !plainLabel(a) -> b
            a.isEstimatedSize && !b.isEstimatedSize -> b
            else -> a
        }
        val twin = if (base === a) b else a
        // A fresh twin proves the row in this walk, so the
        // recorded-candidate label survives only when both
        // descriptions are recorded.
        var merged = base.copy(
            isRecordedCandidate = a.isRecordedCandidate &&
                b.isRecordedCandidate,
        )
        // A sample-rate twin keeps the verified/higher rate: the
        // 96 kHz the playing header confirms, not the 48 kHz
        // default the other hook stamped on the same bytes, and
        // not an unstated rate when the twin stated 48 kHz.
        val bestRate = maxOf(merged.sampleRateHz ?: 0, twin.sampleRateHz ?: 0)
        if (bestRate > 0 && bestRate != (merged.sampleRateHz ?: 0)) {
            val khz = String.format(Locale.US, "%.1f", bestRate / 1000.0)
                .removeSuffix(".0")
            val rateLabel = "$khz kHz"
            val khzRegex = Regex("\\d+(\\.\\d+)? kHz")
            // A survivor whose label never stated a rate has no
            // kHz text to replace, so insert the rate where the
            // label builder would have put it: before the kbps
            // part, else before the trailing "(source)".
            val newLabel = when {
                khzRegex.containsMatchIn(merged.label) ->
                    merged.label.replace(khzRegex, rateLabel)
                else -> {
                    val kbpsPart = Regex(" • \\d+ kbps").find(merged.label)
                    when {
                        kbpsPart != null -> merged.label.replaceRange(
                            kbpsPart.range.first,
                            kbpsPart.range.first,
                            " • $rateLabel",
                        )
                        merged.label.endsWith(")") &&
                            " (" in merged.label ->
                            merged.label.replaceRange(
                                merged.label.lastIndexOf(" ("),
                                merged.label.lastIndexOf(" ("),
                                " • $rateLabel",
                            )
                        else -> merged.label + " • $rateLabel"
                    }
                }
            }
            merged = merged.copy(
                sampleRateHz = bestRate,
                label = newLabel,
            )
        }
        if (reportsPcmRate(merged) && !reportsPcmRate(twin) &&
            (twin.bitrateKbps ?: 0) > 0
        ) {
            merged = merged.copy(bitrateKbps = twin.bitrateKbps)
        }
        if (merged.isEstimatedSize && !twin.isEstimatedSize &&
            (twin.sizeBytes ?: 0L) > 0L
        ) {
            // The measured twin's figures replace the estimate
            // wholesale: size and the kbps measured from it. The
            // built-in JioSaavn survivor kept its nominal 320 kbps
            // beside the extension twin's measured 7.7 MB, a pair
            // no duration reconciles. A PCM-rate twin kbps is not
            // a measurement and never replaces a compressed rate.
            val measuredKbps = twin.bitrateKbps?.takeIf {
                it > 0 && !reportsPcmRate(twin)
            }
            merged = merged.copy(
                sizeBytes = twin.sizeBytes,
                isEstimatedSize = false,
                formattedSize = twin.formattedSize,
                bitrateKbps = measuredKbps ?: merged.bitrateKbps,
            )
            if (measuredKbps != null) {
                val kbpsPart = Regex("\\d+ kbps").find(merged.label)
                if (kbpsPart != null) {
                    merged = merged.copy(
                        label = merged.label.replaceRange(
                            kbpsPart.range,
                            "$measuredKbps kbps",
                        ),
                    )
                }
            }
        }
        return merged
    }

    /**
     * [options] with identical rows collapsed. Re-run after every
     * size probe patches a row, so an estimated twin and its probed
     * original collapse once their figures converge; the merged
     * row keeps the named provider and the probed figures — see
     * [mergeDuplicateOptions].
     */
    internal fun dedupeDownloadOptions(
        options: List<DownloadFormatOption>,
    ): List<DownloadFormatOption> {
        val kept = mutableListOf<DownloadFormatOption>()
        for (option in options) {
            val index = kept.indexOfFirst { isDuplicateDownloadOption(it, option) }
            if (index < 0) {
                kept += option
            } else {
                kept[index] = mergeDuplicateOptions(kept[index], option)
            }
        }
        return kept
    }

    /**
     * Diagnostic line naming a recorded-candidate row as
     * an earlier resolve's candidate, not this walk's
     * answer, so provider outcome lines and the row list
     * agree. Compact summary reads it as
     * "Recorded candidate: earlier resolve".
     */
    internal fun recordedCandidateDiagnostic(sourceName: String?): String =
        "Recorded candidate: earlier resolve" +
            (sourceName?.takeIf { it.isNotBlank() }
                ?.let { " ($it, not this walk)" }
                ?: " (not this walk)")

    /**
     * Soft-complete for one snapshot: usable formats are in and
     * nothing but the unified addon/extension walk is still
     * pending. Latching ([alreadySettled]) makes it monotonic
     * even if a later snapshot momentarily disagrees.
     */
    internal fun settledSnapshot(
        formatsPresent: Boolean,
        nonUnifiedPendingEmpty: Boolean,
        alreadySettled: Boolean,
    ): Boolean =
        alreadySettled || (formatsPresent && nonUnifiedPendingEmpty)

    /**
     * Merges a reported unified pending list monotonically: the
     * first report seeds the set, later reports only shrink it.
     * Pending callbacks are launched onto a pool and can land out
     * of order; without this a stale report would resurrect a
     * provider that already answered.
     */
    internal fun shrinkPendingNames(
        current: Set<String>,
        reported: List<String>,
        seen: Boolean,
    ): Set<String> =
        if (!seen) {
            reported.toCollection(linkedSetOf())
        } else {
            current.intersect(reported.toSet())
        }

    suspend fun resolveFormats(song: Song): List<DownloadFormatOption> = withContext(Dispatchers.IO) {
        resolveFormatsFlow(song).last().formats
    }

    /**
     * Progressively resolves downloadable formats across ALL active Group 2 Download Providers
     * (active playing stream, UMtify / custom addons, JioSaavn, YouTube Music).
     */
    fun resolveFormatsFlow(song: Song): Flow<DownloadFormatProgress> = channelFlow {
        val durationSec = (song.durationMillis() / 1000).toInt().takeIf { it > 0 } ?: 210
        val target = TrackMatcher.targetOf(song)
        val allowAtmos = AppSettings.dolbyAtmos.value
        val producerScope = this

        val cacheKey = cacheKeyFor(song, allowAtmos)
        manifestCache.get(cacheKey)?.let { cached ->
            send(
                DownloadFormatProgress(
                    formats = dedupeDownloadOptions(cached),
                    pendingProviders = emptyList(),
                    isComplete = true,
                    isSettled = true,
                ),
            )
            return@channelFlow
        }

        val addonSourcesEnabled = SourceRegistry.downloadableAddonSources().isNotEmpty()
        val jioSaavnEnabled = SourceRegistry.isDownloadProviderEnabled { it.kind == SourceKind.JIOSAAVN }
        // Only a genuine YouTube id: addon/local rows carry wrapped
        // or foreign ids that resolve to nothing and only delay the
        // sheet's completion.
        val youtubeEnabled = SourceRegistry.parseTrackKey(song.videoId) == null &&
            song.videoId.matches(Regex("[A-Za-z0-9_-]{11}"))
        val extensionDownloadEnabled = ExtensionManager.activeDownloadExtensions().isNotEmpty()
        val extensionAudioEnabled = ExtensionManager.activeAudioExtensions().isNotEmpty()

        // JioSaavn / YouTube are single jobs tracked by name here.
        // The unified addon/extension walk reports its own
        // per-provider pending names (Qobuz, Lossless FLAC, each
        // addon) through onPendingProviders instead of one lumped
        // "UMtify"/"Extensions" label that hid who was slow.
        val pendingNames = linkedSetOf<String>()
        if (jioSaavnEnabled) pendingNames.add("JioSaavn")
        if (youtubeEnabled) pendingNames.add("YouTube Music")
        val unifiedExpected = addonSourcesEnabled ||
            extensionDownloadEnabled || extensionAudioEnabled
        val unifiedPendingNames = linkedSetOf<String>()
        var unifiedPendingSeen = false
        var unifiedDone = !unifiedExpected
        // Main window (15s) closes while a provider-race late lane
        // may still run to 20s: completion for batch purposes is
        // main-window completion, the late row still appends.
        var mainWindowDone = false
        val latePendingNames: Set<String> =
            (ExtensionManager.streamingEnabledExtensions() +
                ExtensionManager.activeDownloadExtensions())
                .distinctBy { it.id }
                .filter { ExtensionManager.hasProviderLanes(it) }
                .map { it.manifest.name }
                .toSet()
        var settledEmitted = false

        val stateMutex = Mutex()
        val providerDiagnostics = java.util.concurrent.atomic.AtomicReference<List<String>>(
            emptyList(),
        )
        val collected = mutableListOf<DownloadFormatOption>()
        // A partial manifest (a provider timed out / errored / never
        // answered) must not be cached as complete: reopening the
        // sheet would replay Qobuz-only for the whole TTL and never
        // re-ask Lossless FLAC / Deezer.
        fun diagnosticsComplete(): Boolean =
            providerDiagnostics.get().none { line ->
                ": timeout" in line || ": error" in line ||
                    ": waiting" in line ||
                    "; timeout" in line || "; error" in line
            }
        val seenProviderFormatKeys = HashSet<String>()

        /**
         * Monotonic suffix source for de-duplicating option ids, only ever
         * touched under [stateMutex]. `collected.size` was used before and
         * can collide: ids `a`, `a_2` (natural), then a second `a` suffixed
         * with size 2 mints a duplicate `a_2` — and duplicate ids crash the
         * sheet's LazyColumn.
         */
        var nextDuplicateIdSuffix = 1

        fun sortOptions(list: List<DownloadFormatOption>): List<DownloadFormatOption> =
            dedupeDownloadOptions(list).sortedWith(
                compareByDescending<DownloadFormatOption> { it.isDolbyAtmos }
                    .thenByDescending { it.isLossless && (it.bitDepth ?: 0) > 16 }
                    .thenByDescending { it.isLossless }
                    .thenByDescending { it.fileExtension.equals("m4a", ignoreCase = true) && (it.bitrateKbps ?: 0) >= 256 }
                    .thenByDescending { it.bitrateKbps ?: 0 },
            )

        // Completion is monotonic: pending names only shrink, the
        // unified walk only finishes once, and settled latches.
        // Call only under [stateMutex].
        fun completeLocked(): Boolean =
            // Complete means the unified lossless walk truly
            // ended; main-window expiry is settled, not
            // complete, or batch pricing counts a track
            // before its late FLAC lane answers.
            pendingNames.isEmpty() && unifiedDone &&
                unifiedPendingNames.isEmpty()

        fun progressLocked(): DownloadFormatProgress {
            val complete = completeLocked()
            if (settledSnapshot(
                    formatsPresent = collected.isNotEmpty(),
                    nonUnifiedPendingEmpty = pendingNames.isEmpty(),
                    alreadySettled = settledEmitted,
                )
            ) {
                settledEmitted = true
            }
            // A recorded candidate row is not this walk's
            // answer: name it in the diagnostics so a
            // provider line ("Lossless FLAC: lossy") beside
            // its lossless row does not contradict itself.
            val recorded = collected.firstOrNull { it.isRecordedCandidate }
            val diagnostics = if (recorded == null) {
                providerDiagnostics.get()
            } else {
                providerDiagnostics.get() + recordedCandidateDiagnostic(
                    recorded.displaySourceName ?: recorded.sourceName,
                )
            }
            return DownloadFormatProgress(
                formats = sortOptions(collected),
                pendingProviders = (pendingNames + unifiedPendingNames)
                    .distinct(),
                isComplete = complete,
                providerDiagnostics = diagnostics,
                isSettled = settledEmitted,
            )
        }

        /**
         * Asynchronous size probe for one already-emitted lossless option:
         * patches its size/bitrate in place (or drops it when the probed
         * size exposes a mislabeled lossy stream) and emits an updated
         * snapshot. Runs outside the provider coroutines so neither the
         * sheet nor batch completion waits on it; formats stay tappable
         * with their estimated size meanwhile.
         */
        suspend fun probeAndPatch(optionId: String, draft: OptionDraft) {
            val probedBytes = probeSemaphore.withPermit {
                probeContentLength(draft.streamUrl, draft.headers)
            } ?: return
            StreamByteTelemetry.recordKnownTotal(draft.streamUrl, probedBytes)
            stateMutex.withLock {
                val index = collected.indexOfFirst { it.id == optionId }
                if (index >= 0) {
                    if (FormatSizeEstimator.isMislabeledLossless(
                            draft.isLossless, probedBytes, durationSec, draft.codec,
                        )
                    ) {
                        collected.removeAt(index)
                    } else {
                        val isActiveOption = draft.id.contains("_active")
                        val resolvedKbps = when {
                            isActiveOption && draft.bitrateKbps > 0 &&
                                !draft.isLossless ->
                                NerdStats.honestKbps(
                                    draft.bitrateKbps, probedBytes,
                                    durationSec * 1000L,
                                )
                            draft.isLossless || draft.bitrateKbps <= 0 ->
                                FormatSizeEstimator.kbpsFromBytes(probedBytes, durationSec)
                            else -> NerdStats.honestKbps(
                                collected[index].bitrateKbps, probedBytes,
                                durationSec * 1000L,
                            )
                        }
                        collected[index] = collected[index].copy(
                            bitrateKbps = resolvedKbps,
                            sizeBytes = probedBytes,
                            isEstimatedSize = false,
                            formattedSize = FormatSizeEstimator.formatSize(probedBytes, false),
                        )
                    }
                    // Never cache before the unified walk truly
                    // ends: a probe landing in the late window
                    // must not cache a manifest missing the late
                    // FLAC row still in flight.
                    if (unifiedDone && completeLocked() &&
                        collected.any { it.isLossless } &&
                        diagnosticsComplete()
                    ) {
                        manifestCache.put(cacheKey, sortOptions(collected))
                    }
                    send(progressLocked())
                }
            }
        }

        /**
         * Emits [drafts] immediately with exact (`clen`/local file) or
         * estimated (duration × bitrate) sizes — never awaiting a HEAD
         * probe first. Lossless options whose real size is still unknown
         * are probed afterwards via [probeAndPatch]; lossy options with
         * known kbps are never probed.
         */
        suspend fun finalizeDraftsAndEmit(
            providerName: String?,
            drafts: List<OptionDraft>,
            markDone: Boolean = true,
        ) {
            val probeTasks = mutableListOf<Pair<String, OptionDraft>>()
            stateMutex.withLock {
                if (markDone && providerName != null) {
                    pendingNames.remove(providerName)
                }
                drafts.forEach { draft ->
                    // A provider row naming a local file outside the app's
                    // own roots is not listed at all: choosing it could
                    // only copy that file into Music/UMtify.
                    if (Downloads.isLocalDownloadUrl(draft.streamUrl) &&
                        Downloads.allowedLocalFile(draft.streamUrl) == null
                    ) {
                        return@forEach
                    }
                    val localBytes = localFileLength(draft.streamUrl)
                    val initial = FormatSizeEstimator.initialSize(
                        isLossless = draft.isLossless,
                        bitDepth = draft.bitDepth,
                        declaredKbps = draft.bitrateKbps,
                        durationSec = durationSec,
                        streamUrl = draft.streamUrl,
                    )
                    val statedBytes = draft.sizeBytes?.takeIf { it > 0L }
                    val bytes = localBytes ?: statedBytes ?: initial.bytes
                    val isEst = localBytes == null && statedBytes == null &&
                        initial.isEstimated
                    // Exact size over duration outranks a declared
                    // kbps it contradicts (the 320 kbps label over a
                    // 2.4 MB / ~128 kbps AAC file), and fills in a
                    // kbps nobody stated. Estimated sizes never do:
                    // they were derived from the declared kbps.
                    val honestKbps = NerdStats.honestKbps(
                        declaredKbps = draft.bitrateKbps.takeIf { it > 0 },
                        exactSizeBytes = bytes.takeIf { !isEst },
                        durationMs = durationSec * 1000L,
                    )
                    if (!isEst) {
                        // Share the exact size with playback telemetry
                        // under this exact stream URL, so the pill
                        // knows what the picker knows if this stream
                        // is the one playing.
                        StreamByteTelemetry.recordKnownTotal(draft.streamUrl, bytes)
                    }
                    val opt = DownloadFormatOption(
                        id = draft.id,
                        label = draft.label,
                        codec = draft.codec,
                        bitrateKbps = honestKbps,
                        sampleRateHz = draft.sampleRateHz,
                        bitDepth = draft.bitDepth,
                        sizeBytes = bytes,
                        isEstimatedSize = isEst,
                        formattedSize = FormatSizeEstimator.formatSize(bytes, isEst),
                        streamUrl = draft.streamUrl,
                        fileExtension = draft.fileExtension,
                        isLossless = draft.isLossless,
                        isDolbyAtmos = draft.isDolbyAtmos,
                        headers = draft.headers,
                        sourceName = draft.sourceName,
                        sourceConfigId = draft.sourceConfigId,
                        isRecordedCandidate = draft.isRecordedCandidate,
                        durationSec = draft.durationSec,
                        expiresAtMs = draft.expiresAtMs,
                    )
                    val slug = providerSlug(opt.sourceName ?: providerName ?: "source")
                    // Dedup keys carry the stable source id when the
                    // row has one: slug+URL keys dropped a distinct
                    // same-name extension's row before dedupe ever
                    // saw it. The slug remains only for rows with no
                    // id (built-ins, the active stream).
                    val identity = opt.sourceConfigId ?: slug
                    val tierKey = "${identity}_${opt.codec}_${opt.bitDepth ?: 0}_${opt.bitrateKbps ?: 0}_${opt.streamUrl}"
                    val urlKey = "url:${identity}:${opt.streamUrl}"
                    // Identical row through another hook/URL of the same
                    // source: same display identity, one row.
                    val displayKey =
                        "row:${opt.sourceConfigId ?: slug}:${downloadOptionKey(opt)}"
                    val isNewTier = seenProviderFormatKeys.add(tierKey)
                    val isNewUrl = seenProviderFormatKeys.add(urlKey)
                    val isNewRow = seenProviderFormatKeys.add(displayKey)
                    if (isNewTier && isNewUrl && isNewRow) {
                        // Ensure globally unique option ID across all providers & LazyColumn items.
                        // The suffix counter only moves forward and the
                        // candidate is rechecked, so a minted id can never
                        // equal a natural id already collected (or one
                        // minted earlier).
                        val baseId = if (opt.id.startsWith(slug)) opt.id else "${slug}_${opt.id}"
                        var uniqueId = baseId
                        while (collected.any { it.id == uniqueId }) {
                            uniqueId = "${baseId}_${nextDuplicateIdSuffix++}"
                        }
                        collected.add(opt.copy(id = uniqueId))
                        if (localBytes == null && FormatSizeEstimator.needsProbe(
                                draft.isLossless, draft.bitrateKbps, draft.streamUrl,
                            )
                        ) {
                            probeTasks.add(uniqueId to draft)
                        }
                    }
                }
                // Send under the lock so snapshots can never overtake each
                // other (a probe patch vs. the final state) out of order.
                send(progressLocked())
            }
            // Probe after emission, detached from the provider coroutine:
            // the flow's final state does not wait for these.
            probeTasks.forEach { (optionId, draft) ->
                producerScope.launch(Dispatchers.IO) { probeAndPatch(optionId, draft) }
            }
        }

        // 1. Emit active playing FLAC / Hi-Res / Dolby Atmos stream immediately (<100ms)
        val activeStream = resolveActivePlayingStream(song)
        if (activeStream != null) {
            val srcName = activeStream.sourceName?.takeIf { it.isNotBlank() } ?: "UMtify"
            val draft = draftFromStream(
                "active", activeStream, srcName,
                isRecordedCandidate = true,
            )
            if (draft != null) {
                finalizeDraftsAndEmit(null, listOf(draft), markDone = false)
            }
        }

        // Launch all providers concurrently on Dispatchers.IO
        coroutineScope {
            if (unifiedExpected && latePendingNames.isNotEmpty()) {
                launch(Dispatchers.IO) {
                    kotlinx.coroutines.delay(20_000L)
                    stateMutex.withLock {
                        if (!unifiedDone) {
                            mainWindowDone = true
                            send(progressLocked())
                        }
                    }
                }
            }
            // 2. Addons + extensions through the unified lossless
            // resolver — the exact provider jobs, metadata query,
            // headers and candidate conversion playback upgrade uses,
            // so a FLAC listed here is a FLAC playback can stream.
            // Candidates emit progressively as each provider answers.
            if (addonSourcesEnabled || extensionDownloadEnabled || extensionAudioEnabled) {
                launch(Dispatchers.IO) {
                    val streams = runCatching {
                        // Every enabled addon/extension/module gets the
                        // full window: rows emit progressively as each
                        // answers, and a slower 24-bit provider is not
                        // cut off at 7.5s just because Qobuz was fast.
                        withTimeoutOrNull(26_000L) {
                            SourceResolver.resolveAllAddonDownloadStreams(
                                target = target,
                                wantsDolbyAtmos = allowAtmos,
                                wantsLossless = true,
                                trackIdHint = song.videoId,
                                timeoutMs = 20_000L,
                                lateTimeoutMs = 25_000L,
                                onProgress = { partial ->
                                    val drafts = partial.mapIndexedNotNull { idx, stream ->
                                        draftFromStream(
                                            "unified_$idx",
                                            stream,
                                            stream.sourceName ?: "UMtify",
                                        )
                                    }
                                    producerScope.launch(Dispatchers.IO) {
                                        finalizeDraftsAndEmit(null, drafts, markDone = false)
                                    }
                                },
                                onProviderDiagnostics = { lines ->
                                    providerDiagnostics.set(lines)
                                    producerScope.launch(Dispatchers.IO) {
                                        finalizeDraftsAndEmit(null, emptyList(), markDone = false)
                                    }
                                },
                                onPendingProviders = { names ->
                                    producerScope.launch(Dispatchers.IO) {
                                        stateMutex.withLock {
                                            if (!unifiedDone) {
                                                val shrunk =
                                                    shrinkPendingNames(
                                                        unifiedPendingNames,
                                                        names,
                                                        unifiedPendingSeen,
                                                    )
                                                unifiedPendingSeen = true
                                                unifiedPendingNames.clear()
                                                unifiedPendingNames.addAll(shrunk)
                                            }
                                            send(progressLocked())
                                        }
                                    }
                                },
                            )
                        }
                    }.getOrNull().orEmpty()
                    val drafts = streams.mapIndexedNotNull { idx, stream ->
                        draftFromStream("unified_$idx", stream, stream.sourceName ?: "UMtify")
                    }
                    // The walk is over whatever its diagnostics say:
                    // late pending callbacks must not resurrect it.
                    stateMutex.withLock {
                        unifiedDone = true
                        unifiedPendingNames.clear()
                    }
                    finalizeDraftsAndEmit(null, drafts, markDone = false)
                }
            }

            // 3. Built-in JioSaavn 320 kbps AAC (runs concurrently in step 4)

            // 4. JioSaavn 320 kbps AAC
            if (jioSaavnEnabled) {
                launch(Dispatchers.IO) {
                    val stream = runCatching {
                        withTimeoutOrNull(8_000L) {
                            val jioSaavnConfig = SourceRegistry.configs.value.firstOrNull { it.kind == SourceKind.JIOSAAVN }
                                ?: SourceConfig(kind = SourceKind.JIOSAAVN, enabled = true)
                            val source = JioSaavnSource(jioSaavnConfig)
                            val queries = TrackMatcher.queries(target)
                            var found: SourceStream? = null
                            for (q in queries) {
                                if (found != null) break
                                val candidates = source.search(q, limit = 10)
                                if (candidates.isEmpty()) continue
                                val ranked = TrackMatcher.ranked(candidates, target)
                                val tol = AppSettings.upgradeLengthSlackSeconds.value
                                val close = ranked.filter {
                                    TrackMatcher.withinSeconds(it, target, tol)
                                }.ifEmpty { ranked }
                                for (match in close.take(3)) {
                                    val trackId = SourceRegistry.parseTrackKey(match.videoId)?.second
                                        ?: match.videoId
                                    val st = source.stream(trackId, StreamRequest.Best)
                                    if (st != null && st.url.isNotBlank() &&
                                        (st.format.kbps ?: 0) >= 96
                                    ) {
                                        found = st.copy(sourceName = "JioSaavn")
                                        break
                                    }
                                }
                            }
                            found
                        }
                    }.getOrNull()

                    val drafts = if (stream != null) {
                        // Stated kbps only; 0 = unknown, measured from
                        // exact size in finalize/probe, never stamped
                        // as a fabricated 320.
                        val kbps = stream.format.kbps ?: 0
                        listOf(
                            OptionDraft(
                                id = "jiosaavn_m4a_$kbps",
                                label = if (kbps > 0) {
                                    "M4A / AAC • $kbps kbps (JioSaavn)"
                                } else {
                                    "M4A / AAC (JioSaavn)"
                                },
                                codec = "aac",
                                bitrateKbps = kbps,
                                sampleRateHz = null,
                                bitDepth = null,
                                streamUrl = LosslessAudioProvider.forceHttps(stream.url),
                                fileExtension = "m4a",
                                isLossless = false,
                                headers = stream.headers,
                                sourceName = "JioSaavn",
                            )
                        )
                    } else emptyList()
                    finalizeDraftsAndEmit("JioSaavn", drafts)
                }
            }

            // 5. YouTube Music (Opus High, M4A / AAC, Opus Medium)
            if (youtubeEnabled) {
                launch(Dispatchers.IO) {
                    val (opusHigh, m4a, opusMed) = coroutineScope {
                        val oH = async {
                            runCatching { withTimeoutOrNull(6000L) { StreamResolver.resolveForDownload(song.videoId, maxKbps = 256, requireM4a = false) } }.getOrNull()
                        }
                        val m = async {
                            runCatching { withTimeoutOrNull(6000L) { StreamResolver.resolveForDownload(song.videoId, maxKbps = 256, requireM4a = true) } }.getOrNull()
                        }
                        val oM = async {
                            runCatching { withTimeoutOrNull(6000L) { StreamResolver.resolveForDownload(song.videoId, maxKbps = 96, requireM4a = false) } }.getOrNull()
                        }
                        Triple(oH.await(), m.await(), oM.await())
                    }
                    val drafts = mutableListOf<OptionDraft>()
                    if (opusHigh != null && opusHigh.url.isNotBlank()) {
                        drafts.add(
                            OptionDraft(
                                id = "youtube_music_opus_high",
                                label = "Opus • High (${opusHigh.kbps} kbps)",
                                codec = "opus",
                                bitrateKbps = opusHigh.kbps,
                                sampleRateHz = null,
                                bitDepth = null,
                                streamUrl = LosslessAudioProvider.forceHttps(opusHigh.url),
                                fileExtension = "opus",
                                isLossless = false,
                                sourceName = "YouTube Music",
                            )
                        )
                    }
                    if (m4a != null && m4a.url.isNotBlank()) {
                        drafts.add(
                            OptionDraft(
                                id = "youtube_music_m4a_high",
                                label = "M4A / AAC • Standard (${m4a.kbps} kbps)",
                                codec = "aac",
                                bitrateKbps = m4a.kbps,
                                sampleRateHz = null,
                                bitDepth = null,
                                streamUrl = LosslessAudioProvider.forceHttps(m4a.url),
                                fileExtension = "m4a",
                                isLossless = false,
                                sourceName = "YouTube Music",
                            )
                        )
                    }
                    if (opusMed != null && opusMed.url.isNotBlank() && (opusHigh == null || opusMed.kbps < opusHigh.kbps)) {
                        drafts.add(
                            OptionDraft(
                                id = "youtube_music_opus_med",
                                label = "Opus • Medium (${opusMed.kbps} kbps)",
                                codec = "opus",
                                bitrateKbps = opusMed.kbps,
                                sampleRateHz = null,
                                bitDepth = null,
                                streamUrl = LosslessAudioProvider.forceHttps(opusMed.url),
                                fileExtension = "opus",
                                isLossless = false,
                                sourceName = "YouTube Music",
                            )
                        )
                    }
                    finalizeDraftsAndEmit("YouTube Music", drafts)
                }
            }

            // If zero providers were enabled at all, emit empty completed state immediately
            if (pendingNames.isEmpty() && !unifiedExpected &&
                activeStream == null
            ) {
                send(DownloadFormatProgress(emptyList(), emptyList(), isComplete = true))
            }
        }

        // Ensure final completed state is emitted when coroutineScope
        // completes. Outstanding lossless probes may still patch sizes
        // afterwards; they re-emit and refresh the cache when they land.
        // Only non-empty manifests are cached (see FormatManifestCache).
        stateMutex.withLock {
            pendingNames.clear()
            val sorted = sortOptions(collected)
            // Lossy-only / clean-none manifests are not
            // cached: reopening re-asks every enabled source
            // instead of replaying no-FLAC for the TTL.
            if (diagnosticsComplete() &&
                sorted.any { it.isLossless }
            ) {
                manifestCache.put(cacheKey, sorted)
            }
            send(
                DownloadFormatProgress(
                    formats = sorted,
                    pendingProviders = emptyList(),
                    isComplete = true,
                    providerDiagnostics = providerDiagnostics.get() +
                        listOfNotNull(
                            sorted.firstOrNull { it.isRecordedCandidate }
                                ?.let {
                                    recordedCandidateDiagnostic(
                                        it.displaySourceName ?: it.sourceName,
                                    )
                                },
                        ),
                    isSettled = settledEmitted || sorted.isNotEmpty(),
                ),
            )
        }
    }

    private fun draftFromStream(
        idSuffix: String,
        stream: SourceStream,
        fallbackSourceName: String,
        isRecordedCandidate: Boolean = false,
    ): OptionDraft? {
        val isLocalFile = Downloads.isLocalDownloadUrl(stream.url)
        if (isLocalFile && Downloads.allowedLocalFile(stream.url) == null) return null
        // Keep the URL exactly as the source signed it: rewriting
        // http→https breaks http-only / scheme-signed links, and a
        // data: DASH manifest is a real downloadable row.
        val safeUrl = stream.url.trim()
        if (!isLocalFile &&
            !safeUrl.startsWith("https://", ignoreCase = true) &&
            !safeUrl.startsWith("http://", ignoreCase = true) &&
            !safeUrl.startsWith("data:application/dash+xml", ignoreCase = true)
        ) {
            return null
        }
        val rawSrcName = stream.sourceName?.takeIf { it.isNotBlank() }
            ?: stream.sourceConfigId?.let { SourceRegistry.config(it)?.displayName }
            ?: fallbackSourceName
        val pSlug = providerSlug(rawSrcName)
        val headers = if (stream.headers.any { it.key.equals("User-Agent", ignoreCase = true) }) {
            stream.headers
        } else {
            stream.headers + ("User-Agent" to DEFAULT_UA)
        }

        val codecLower = stream.format.codec?.lowercase(Locale.ROOT).orEmpty()
        // mp4/m4a containers hold AAC here (JioSaavn's _320.mp4);
        // without them a stated-mp4 row escaped the lossy check.
        val isKnownLossyCodec = codecLower.contains("opus") ||
            codecLower.contains("vorbis") ||
            codecLower.contains("aac") ||
            codecLower.contains("mp4a") ||
            codecLower == "mp4" || codecLower == "m4a" ||
            codecLower.contains("mp3")
        val urlPathLower = safeUrl.substringBefore('?').lowercase(Locale.ROOT)
        val looksLikeFlacUrl = urlPathLower.endsWith(".flac") ||
            urlPathLower.endsWith(".alac") ||
            urlPathLower.endsWith(".wav") ||
            urlPathLower.endsWith(".aiff") ||
            codecLower.contains("flac") ||
            codecLower.contains("alac") ||
            codecLower.contains("wav") ||
            codecLower.contains("aiff")

        // The row's own classification decides its source label: a
        // lossy rendition from an extension named "Lossless FLAC"
        // displays its upstream ("JioSaavn (Ext)", distinct from the
        // built-in JioSaavn row), never the extension's quality
        // words. Genuine FLAC keeps "Lossless FLAC · NetEase".
        val draftIsLossless = !stream.format.isDolbyAtmos &&
            !isKnownLossyCodec &&
            (stream.format.isLossless == true || looksLikeFlacUrl ||
                safeUrl.startsWith("data:application/dash+xml", ignoreCase = true))
        // Resolved from the row's own metadata, URL host
        // included: a saavncdn AAC row is "JioSaavn (Ext)" from
        // an extension/addon even when the hook named no
        // upstream, and never "Unknown"/"Lossless FLAC".
        val srcName = SourceLabels.resolveDisplaySourceName(
            raw = rawSrcName,
            isLossless = draftIsLossless,
            url = safeUrl,
            fromExtension = stream.sourceConfigId != null,
            fallback = "Extension",
        ) ?: "Extension"

        return when {
            stream.format.isDolbyAtmos -> {
                val kbps = stream.format.kbps ?: 0
                OptionDraft(
                    id = "${pSlug}_atmos_$idSuffix",
                    label = "Dolby Atmos • E-AC-3 ($srcName)",
                    codec = stream.format.codec ?: "eac3-joc",
                    bitrateKbps = kbps,
                    sampleRateHz = stream.format.sampleRateHz,
                    bitDepth = stream.format.bitDepth,
                    streamUrl = safeUrl,
                    fileExtension = "m4a",
                    isLossless = false,
                    isDolbyAtmos = true,
                    headers = headers,
                    sourceName = srcName,
                    sourceConfigId = stream.sourceConfigId,
                    sizeBytes = stream.format.sizeBytes,
                    isRecordedCandidate = isRecordedCandidate,
                    durationSec = stream.durationSec,
                    expiresAtMs = stream.expiresAtMs,
                )
            }
            !isKnownLossyCodec &&
                (stream.format.isLossless == true || looksLikeFlacUrl ||
                    safeUrl.startsWith("data:application/dash+xml", ignoreCase = true)) -> {
                // Stated depth/rate only: unstated stays unknown in
                // the label and the row, never stamped 16-bit /
                // 44.1 kHz (or 96 kHz for a stated 24-bit).
                val bd = stream.format.bitDepth
                val sr = stream.format.sampleRateHz
                val statedKbps = stream.format.kbps ?: 0
                // The stated codec, else the URL's own extension:
                // an ALAC/WAV/AIFF row is never relabelled FLAC
                // just because its codec field was blank, and a
                // claimed-lossless row with no codec anywhere is
                // "lossless", not FLAC.
                val fmtCodec = when {
                    codecLower.contains("alac") || urlPathLower.endsWith(".alac") -> "alac"
                    codecLower.contains("wav") || urlPathLower.endsWith(".wav") -> "wav"
                    codecLower.contains("aiff") || urlPathLower.endsWith(".aiff") -> "aiff"
                    codecLower.contains("flac") || urlPathLower.endsWith(".flac") ||
                        safeUrl.startsWith(
                            "data:application/dash+xml", ignoreCase = true,
                        ) -> "flac"
                    else -> "lossless"
                }
                val fmtBadge = if (fmtCodec == "lossless") {
                    "Lossless"
                } else {
                    fmtCodec.uppercase(Locale.ROOT)
                }
                val fmtExt = when (fmtCodec) {
                    "alac" -> "m4a"
                    // Unknown container: file under the URL's own
                    // suffix when it names one, else an honest
                    // .lossless rather than a fabricated .flac.
                    "lossless" -> urlPathLower.substringAfterLast('.', "")
                        .takeIf { it in setOf("flac", "m4a", "wav", "aiff", "ape", "wv") }
                        ?: "lossless"
                    else -> fmtCodec
                }
                val labelParts = listOfNotNull(
                    fmtBadge,
                    bd?.let { "$it-bit" },
                    sr?.let {
                        String.format(Locale.US, "%.1f", it / 1000.0)
                            .removeSuffix(".0") + " kHz"
                    },
                    statedKbps.takeIf { it > 0 }?.let { "$it kbps" },
                )
                OptionDraft(
                    id = "${pSlug}_${fmtCodec}_${bd ?: 0}_$idSuffix",
                    label = labelParts.joinToString(" • ") + " ($srcName)",
                    codec = fmtCodec,
                    bitrateKbps = statedKbps,
                    sampleRateHz = sr,
                    bitDepth = bd,
                    streamUrl = safeUrl,
                    fileExtension = fmtExt,
                    isLossless = true,
                    isDolbyAtmos = false,
                    headers = headers,
                    sourceName = srcName,
                    sourceConfigId = stream.sourceConfigId,
                    sizeBytes = stream.format.sizeBytes,
                    isRecordedCandidate = isRecordedCandidate,
                    durationSec = stream.durationSec,
                    expiresAtMs = stream.expiresAtMs,
                )
            }
            codecLower.contains("opus") || codecLower.contains("vorbis") -> {
                val kbps = stream.format.kbps ?: 0
                OptionDraft(
                    id = "${pSlug}_opus_${kbps}_$idSuffix",
                    label = if (kbps > 0) {
                        "Opus • $kbps kbps ($srcName)"
                    } else {
                        "Opus ($srcName)"
                    },
                    codec = "opus",
                    bitrateKbps = kbps,
                    sampleRateHz = stream.format.sampleRateHz,
                    bitDepth = null,
                    streamUrl = safeUrl,
                    fileExtension = "opus",
                    isLossless = false,
                    isDolbyAtmos = false,
                    headers = headers,
                    sourceName = srcName,
                    sourceConfigId = stream.sourceConfigId,
                    sizeBytes = stream.format.sizeBytes,
                    isRecordedCandidate = isRecordedCandidate,
                    durationSec = stream.durationSec,
                    expiresAtMs = stream.expiresAtMs,
                )
            }
            codecLower.contains("mp3") -> {
                val kbps = stream.format.kbps ?: 0
                OptionDraft(
                    id = "${pSlug}_mp3_${kbps}_$idSuffix",
                    label = if (kbps > 0) {
                        "MP3 • $kbps kbps ($srcName)"
                    } else {
                        "MP3 ($srcName)"
                    },
                    codec = "mp3",
                    bitrateKbps = kbps,
                    sampleRateHz = stream.format.sampleRateHz,
                    bitDepth = null,
                    streamUrl = safeUrl,
                    fileExtension = "mp3",
                    isLossless = false,
                    isDolbyAtmos = false,
                    headers = headers,
                    sourceName = srcName,
                    sourceConfigId = stream.sourceConfigId,
                    sizeBytes = stream.format.sizeBytes,
                    isRecordedCandidate = isRecordedCandidate,
                    durationSec = stream.durationSec,
                    expiresAtMs = stream.expiresAtMs,
                )
            }
            else -> {
                // AAC, and every unknown-codec / unstated-kbps answer
                // an enabled addon returned: list it under its real
                // source name instead of silently dropping the file.
                // An unstated codec is "unknown", never stamped AAC.
                val kbps = stream.format.kbps ?: 0
                val codec = stream.format.codec?.takeIf { it.isNotBlank() }
                    ?: "unknown"
                val badge = if (codec == "unknown") {
                    "Unknown format"
                } else {
                    codec.uppercase(Locale.ROOT)
                }
                OptionDraft(
                    id = "${pSlug}_${codec}_${kbps}_$idSuffix",
                    label = if (kbps > 0) {
                        "$badge • $kbps kbps ($srcName)"
                    } else {
                        "$badge ($srcName)"
                    },
                    codec = codec,
                    bitrateKbps = kbps,
                    sampleRateHz = stream.format.sampleRateHz,
                    bitDepth = null,
                    streamUrl = safeUrl,
                    fileExtension = when {
                        codec.contains("mp3") -> "mp3"
                        codec.contains("opus") || codec.contains("ogg") -> "opus"
                        codec == "unknown" -> urlPathLower
                            .substringAfterLast('.', "")
                            .takeIf {
                                it in setOf(
                                    "m4a", "mp3", "opus", "ogg", "aac", "webm",
                                )
                            } ?: "m4a"
                        else -> "m4a"
                    },
                    isLossless = false,
                    isDolbyAtmos = false,
                    headers = headers,
                    sourceName = srcName,
                    sourceConfigId = stream.sourceConfigId,
                    sizeBytes = stream.format.sizeBytes,
                    isRecordedCandidate = isRecordedCandidate,
                    durationSec = stream.durationSec,
                    expiresAtMs = stream.expiresAtMs,
                )
            }
        }
    }

    private fun resolveActivePlayingStream(song: Song): SourceStream? {
        val id = song.videoId
        val rawTrackId = SourceRegistry.parseTrackKey(id)?.second
        val candidate = (StreamChoice.downloadCandidateFor(id)
            ?: QualityUpgrade.forcedForMediaId(id)
            ?: StreamChoice.of(id)
            ?: rawTrackId?.let {
                StreamChoice.downloadCandidateFor(it) ?: StreamChoice.of(it)
            })
            ?.takeIf { stream ->
                val cfgId = stream.sourceConfigId
                when {
                    cfgId != null && cfgId.startsWith("ext:") -> {
                        val extId = cfgId.removePrefix("ext:")
                        ExtensionManager.activeDownloadExtensions().any { it.id == extId }
                    }
                    cfgId != null -> SourceRegistry.isSourceEnabledForDownload(cfgId)
                    else -> SourceRegistry.isAnyAddonEnabledForDownload()
                }
            }
            ?: return null
        if (candidate.url.isBlank()) return null

        val declared = NerdStats.declaredFormat(id)
        val measured = NerdStats.measuredFormat(id)
        val recordedSource = NerdStats.sourceFor(id)
        val urlLower = candidate.url.substringBefore('?').lowercase(Locale.ROOT)
        // Never misclassify YouTube / JioSaavn CDNs as UMtify lossless streams
        if (urlLower.contains("googlevideo.com") ||
            urlLower.contains("youtube.com") ||
            urlLower.contains("saavncdn") ||
            urlLower.contains("jiosaavn")
        ) {
            return null
        }

        val resolvedName = candidate.sourceName?.takeIf { it.isNotBlank() }
            ?: candidate.sourceConfigId?.let { SourceRegistry.config(it)?.displayName }
            ?: recordedSource
            ?: return null
        if (resolvedName.equals("YouTube", ignoreCase = true) ||
            resolvedName.equals("YouTube Music", ignoreCase = true) ||
            resolvedName.equals("JioSaavn", ignoreCase = true)
        ) {
            return null
        }

        val effectiveCodec = (candidate.format.codec ?: measured?.codec ?: declared?.codec)?.lowercase(Locale.ROOT).orEmpty()
        if (effectiveCodec.contains("opus") ||
            effectiveCodec.contains("vorbis") ||
            effectiveCodec.contains("aac") ||
            effectiveCodec.contains("mp4a") ||
            effectiveCodec.contains("mp3")
        ) {
            return null
        }

        val isAtmos = candidate.format.isDolbyAtmos || declared?.isDolbyAtmos == true
        val isGenuinelyLossless = candidate.format.isLossless == true ||
            declared?.isLossless == true ||
            measured?.isLossless == true ||
            urlLower.endsWith(".flac") || urlLower.endsWith(".alac") ||
            urlLower.endsWith(".wav") || urlLower.endsWith(".aiff") ||
            effectiveCodec.contains("flac") ||
            effectiveCodec.contains("alac") ||
            effectiveCodec.contains("wav") ||
            effectiveCodec.contains("aiff")
        if (!isAtmos && !isGenuinelyLossless) return null
        // No 450 kbps floor on a codec-proven lossless stream:
        // a quiet FLAC/ALAC under it is still lossless. (The
        // candidate kbps figure itself stays a claim until measured.)

        val inferredCodec = candidate.format.codec
            ?: measured?.codec
            ?: declared?.codec
            ?: when {
                isAtmos -> "eac3-joc"
                // The URL's named codec before any generic FLAC.
                urlLower.endsWith(".alac") -> "alac"
                urlLower.endsWith(".wav") -> "wav"
                urlLower.endsWith(".aiff") -> "aiff"
                urlLower.endsWith(".flac") || isGenuinelyLossless -> "flac"
                else -> null
            }
        val bestBitDepth = maxOf(
            candidate.format.bitDepth ?: 0,
            declared?.bitDepth ?: 0,
            measured?.bitDepth ?: 0,
        ).takeIf { it > 0 }
        val bestSampleRate = maxOf(
            candidate.format.sampleRateHz ?: 0,
            declared?.sampleRateHz ?: 0,
            measured?.sampleRateHz ?: 0,
        ).takeIf { it > 0 }
        val bestKbps = when {
            (measured?.kbps ?: 0) > 0 && (measured?.isLossless == true || declared?.isLossless == true || candidate.format.isLossless == true) ->
                maxOf(measured?.kbps ?: 0, declared?.kbps ?: 0, candidate.format.kbps ?: 0).takeIf { it > 0 }
            declared?.kbps != null && (declared.isLossless == true || candidate.format.isLossless == true) ->
                maxOf(declared.kbps ?: 0, candidate.format.kbps ?: 0).takeIf { it > 0 }
            else -> candidate.format.kbps ?: measured?.kbps ?: declared?.kbps
        }
        val mergedFormat = candidate.format.copy(
            codec = inferredCodec,
            bitDepth = bestBitDepth,
            sampleRateHz = bestSampleRate,
            kbps = bestKbps,
        )
        return candidate.copy(
            format = mergedFormat,
            sourceName = resolvedName,
        )
    }

    private data class OptionDraft(
        val id: String,
        val label: String,
        val codec: String,
        val bitrateKbps: Int,
        /** Stated sample rate, or null when nobody stated one. */
        val sampleRateHz: Int?,
        /** Stated bit depth, or null when nobody stated one. */
        val bitDepth: Int?,
        val streamUrl: String,
        val fileExtension: String,
        val isLossless: Boolean,
        val isDolbyAtmos: Boolean = false,
        val headers: Map<String, String> = emptyMap(),
        val sourceName: String? = null,
        val sourceConfigId: String? = null,
        /** Exact stated size of this candidate's file, when known. */
        val sizeBytes: Long? = null,
        /** Recorded active/download candidate, not a fresh walk answer. */
        val isRecordedCandidate: Boolean = false,
        val durationSec: Int? = null,
        val expiresAtMs: Long? = null,
    )

    /**
     * Exact size of a local file URL, or null for remote/inline URLs.
     * Only files inside the app's own roots are even stat'ed — a provider
     * must not learn sizes of arbitrary paths through the picker.
     */
    private fun localFileLength(url: String): Long? {
        if (!Downloads.isLocalDownloadUrl(url)) return null
        val f = Downloads.allowedLocalFile(url) ?: return null
        return runCatching {
            f.takeIf { it.isFile && it.length() > 0L }?.length()
        }.getOrNull()
    }

    private fun probeContentLength(
        url: String,
        headers: Map<String, String> = emptyMap(),
    ): Long? {
        localFileLength(url)?.let { return it }
        val safeUrl = LosslessAudioProvider.forceHttps(url)
        if (!safeUrl.startsWith("https://")) return null
        return runCatching {

            fun Request.Builder.applyHeaders(): Request.Builder {
                if (headers.none { it.key.equals("User-Agent", ignoreCase = true) }) {
                    header("User-Agent", DEFAULT_UA)
                }
                headers.forEach { (k, v) -> header(k, v) }
                return this
            }

            val headRequest = Request.Builder()
                .url(safeUrl)
                .head()
                .applyHeaders()
                .build()

            val headLen = probeClient.newCall(headRequest).execute().use { response ->
                if (response.isSuccessful) {
                    response.header("Content-Length")?.toLongOrNull()?.takeIf { it > 0L }
                } else null
            }
            if (headLen != null) return@runCatching headLen

            val rangeRequest = Request.Builder()
                .url(safeUrl)
                .applyHeaders()
                .header("Range", "bytes=0-0")
                .build()
            probeClient.newCall(rangeRequest).execute().use { response ->
                val contentRange = response.header("Content-Range")
                if (contentRange != null && contentRange.contains("/")) {
                    contentRange.substringAfterLast("/").trim().toLongOrNull()?.takeIf { it > 0L }
                } else null
            }
        }.getOrNull()
    }

}
