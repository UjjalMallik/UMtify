package com.music.bitchord.data.stats

import android.os.SystemClock
import com.music.bitchord.CrashDiagnostics
import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.durationMillis
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Turns the player's ticking into the numbers [ListeningStats] keeps.
 *
 * ## Why it samples rather than measures
 *
 * The tempting implementation reads the track's position when it ends and calls
 * that the listening. It is wrong in every direction that matters: a track
 * skipped at 0:20 reports twenty seconds it did play, a track seeked back over
 * reports less than it played, a track left paused for an hour reports the same
 * as one played through, and a track the process is killed under reports
 * nothing at all.
 *
 * So this is fed from the service's existing progress sampler, which only ticks
 * while audio is actually coming out, and each tick contributes the *wall-clock*
 * time since the last one. Seeking cannot inflate it because position is never
 * consulted. Pausing cannot inflate it because no tick happens. The gap either
 * side of a pause is capped at [MAX_STEP_MS], which is what stops an hour on the
 * lock screen from arriving as an hour of listening on the first tick after
 * resume.
 *
 * The service anchors each audible segment at playback start, pause and
 * transition boundaries, so the first and final partial sample intervals count
 * without including the time spent paused or buffering.
 *
 * ## Minutes and plays are different questions
 *
 * Minutes accumulate continuously. A *play* is counted once after thirty
 * audible seconds, or after the full runtime for a shorter track.
 */
object ListeningRecorder {

    private var currentId: String? = null
    private var currentSong: Song? = null
    private var currentDurationMs: Long = 0L
    private var lastSampleAt: Long = 0L
    private var playedThisTrack: Long = 0L
    private var playCounted = false
    private var recorded30s = false
    private var samplesSinceFlush = 0

    /**
     * One tick of the player's sampler.
     *
     * [durationMs] is the decoder's figure when it has one; the row's stated
     * runtime stands in until it does, and a track with neither simply has to
     * clear the thirty-second floor to count as a play.
     */
    @Synchronized
    fun onSample(song: Song, durationMs: Long) {
        val now = SystemClock.elapsedRealtime()
        if (song.videoId != currentId) {
            closeActiveSegment(now)
            if (currentId != null) finishCurrent()
            beginTrack(song, durationMs, now)
            return
        }
        if (lastSampleAt == 0L) {
            lastSampleAt = now
            return
        }
        val step = (now - lastSampleAt).coerceIn(0L, MAX_STEP_MS)
        lastSampleAt = now
        if (step <= 0L) return
        recordStep(song, durationMs, step)

        if (++samplesSinceFlush >= FLUSH_EVERY) {
            samplesSinceFlush = 0
            ListeningStats.flush()
        }
    }

    @Synchronized
    fun onStarted(song: Song, durationMs: Long) {
        if (song.videoId.isBlank()) return
        val now = SystemClock.elapsedRealtime()
        if (song.videoId != currentId) {
            closeActiveSegment(now)
            if (currentId != null) finishCurrent()
            beginTrack(song, durationMs, now)
        } else {
            currentSong = song
            if (durationMs > 0L) currentDurationMs = durationMs
            lastSampleAt = now
        }
    }

    private fun beginTrack(song: Song, durationMs: Long, now: Long) {
        currentId = song.videoId
        currentSong = song
        currentDurationMs = durationMs.takeIf { it > 0L } ?: song.durationMillis()
        lastSampleAt = now
        playedThisTrack = 0L
        playCounted = false
        recorded30s = false
    }

    private fun recordStep(song: Song, durationMs: Long, step: Long) {
        playedThisTrack += step
        if (durationMs > 0L) currentDurationMs = durationMs
        if (playedThisTrack >= 30_000L && !recorded30s) {
            recorded30s = true
            com.music.bitchord.playback.smart.RecommendationEngine.record30SecondPlay(enriched(song))
        }

        val length = currentDurationMs.takeIf { it > 0 } ?: song.durationMillis()
        val threshold = playQualificationThresholdMs(length)
        val counts = !playCounted && playedThisTrack >= threshold
        if (counts) {
            playCounted = true
            if (song.localUri != null || song.localPath != null || song.videoId.startsWith("local:")) {
                com.music.bitchord.playback.smart.RecommendationEngine.recordLocalPlay(song)
            }
        }

        ListeningStats.record(enriched(song), step, counts)
    }

    /** Pause or buffering: retain this track's accumulated audible time. */
    @Synchronized
    fun onPaused() {
        closeActiveSegment(SystemClock.elapsedRealtime())
        ListeningStats.flush()
    }

    /**
     * Playback stopped or moved on.
     *
     * Forgetting the current track is what makes the *next* track start from
     * zero rather than carrying this session's listening into it.
     */
    @Synchronized
    fun onStopped() {
        closeActiveSegment(SystemClock.elapsedRealtime())
        finishCurrent()
        currentId = null
        currentSong = null
        currentDurationMs = 0L
        lastSampleAt = 0L
        playedThisTrack = 0L
        playCounted = false
        recorded30s = false
        samplesSinceFlush = 0
        ListeningStats.flush()
    }

    private fun finishCurrent() {
        currentSong?.let { song ->
            val duration = currentDurationMs.takeIf { it > 0L } ?: song.durationMillis()
            UserTasteEngine.recordListening(
                song = song,
                playedMs = playedThisTrack,
                durationMs = duration,
                countsAsPlay = playCounted,
            )
        }
        if (playedThisTrack in 1..19_999L && currentId != null) {
            com.music.bitchord.playback.smart.RecommendationEngine.recordSkip(currentId!!)
        }
    }

    private fun closeActiveSegment(now: Long) {
        if (lastSampleAt == 0L) return
        val step = (now - lastSampleAt).coerceIn(0L, MAX_STEP_MS)
        lastSampleAt = 0L
        if (step > 0L) currentSong?.let { recordStep(it, currentDurationMs, step) }
    }

    // ── Filling in what the queue didn't carry ──────────────────────────────

    /**
     * What a lookup found out about a track, by video id.
     *
     * ## Why a lookup is needed at all
     *
     * Most tracks reach the player without an album. A row off the home feed,
     * a search hit, an AutoPlay suggestion — none of them state one, because
     * nothing on those surfaces draws one. That is invisible everywhere else in
     * the app and fatal here: an album chart counted off what the queue carries
     * is empty for almost everybody, and the artist rows have no page to open.
     *
     * The player already asks this same question, but only while its screen is
     * up (see MainActivity's `links`), so listening with the phone in a pocket —
     * which is most listening — would be exactly the listening that went
     * uncredited.
     *
     * One request per track, kept for the life of the process, and the answer is
     * cached a second time by the repository itself.
     */
    private val extras = ConcurrentHashMap<String, Song>()

    /** Ids already sent for, so a track on repeat is asked about once. */
    private val asked = ConcurrentHashMap.newKeySet<String>()

    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + CrashDiagnostics.handler("ListeningRecorder"),
    )

    /**
     * [song] with whatever the lookup has found so far.
     *
     * Returns the song unchanged while the request is in flight rather than
     * holding the sample back: a few seconds filed without an album is a few
     * seconds missing from the album chart, and blocking the sampler on a
     * network call would be a few seconds missing from everything.
     */
    private fun enriched(song: Song): Song {
        extras[song.videoId]?.let { extra ->
            return song.copy(
                artistId = song.artistId ?: extra.artistId,
                albumId = song.albumId ?: extra.albumId,
                albumName = song.albumName ?: extra.albumName,
            )
        }
        if (song.albumName != null && song.artistId != null) return song
        // Only tracks YouTube can answer for. A file on the device and a
        // source-module track both carry ids this endpoint has never heard of,
        // and asking would be a failed request per play, forever.
        if (song.localUri != null || song.videoId.length != YOUTUBE_ID_LENGTH) return song
        if (asked.add(song.videoId)) {
            scope.launch {
                YtMusicRepository.trackLinks(song.videoId).getOrNull()?.let {
                    extras[song.videoId] = it
                }
            }
        }
        return song
    }

    /**
     * The most a single tick may contribute.
     *
     * A shade over the sampler's interval, so an ordinary tick that arrived late
     * — a busy main thread, a device coming out of doze — is still counted in
     * full, while the unbounded gap across a pause is not.
     */
    private const val MAX_STEP_MS = 8_000L

    /** Six ticks — about half a minute of listening between disk writes. */
    private const val FLUSH_EVERY = 6

    /** What a YouTube video id looks like, and nothing else this app plays does. */
    private const val YOUTUBE_ID_LENGTH = 11
}

internal fun playQualificationThresholdMs(durationMs: Long): Long =
    if (durationMs in 1L..29_999L) durationMs else 30_000L
