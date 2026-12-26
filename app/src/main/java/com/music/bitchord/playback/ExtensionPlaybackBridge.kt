package com.music.bitchord.playback

import android.os.Handler
import android.os.Looper
import androidx.media3.common.Player
import com.music.bitchord.data.model.Song
import com.music.bitchord.extensions.ExtensionManager
import com.music.bitchord.extensions.PlaybackSnapshot
import com.music.bitchord.extensions.TrackInfo
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The playback layer's side of Orpheon playback events/control.
 *
 * [PlaybackService]'s existing listener calls [publish] on every
 * player event batch; snapshots are cheap value reads and
 * [ExtensionManager] deduplicates them into real transitions, so
 * nothing here decides what an event is. [installControl] registers
 * the transport executor `myspoti.player.*` reaches: actions run on
 * the main (player) thread, bounded by a latch, and report whether
 * the player actually accepted them.
 */
object ExtensionPlaybackBridge {

    /** The extension-facing track for a queue row. */
    fun trackInfo(song: Song, durationMs: Long = 0L): TrackInfo {
        val artists = song.artists.map { it.name }.filter { it.isNotBlank() }
            .ifEmpty {
                song.artist.split(',', '&').map { it.trim() }
                    .filter { it.isNotBlank() }
            }
            .ifEmpty { listOf(song.artist) }
        return TrackInfo(
            id = song.videoId,
            uri = "umtify:track:${song.videoId}",
            title = song.title,
            artist = artists.firstOrNull() ?: song.artist,
            artists = artists,
            album = song.albumName.orEmpty(),
            durationMs = durationMs.takeIf { it > 0 }
                ?: parseDurationText(song.durationText),
            isrc = song.isrc,
            cover = song.thumbnailUrl,
        )
    }

    internal fun parseDurationText(text: String?): Long {
        val parts = text?.trim()?.split(':') ?: return 0L
        if (parts.size !in 2..3) return 0L
        var seconds = 0L
        for (part in parts) {
            val value = part.trim().toLongOrNull() ?: return 0L
            if (value < 0) return 0L
            seconds = seconds * 60 + value
        }
        return seconds * 1_000L
    }

    /** Reads one snapshot off [player] and hands it to extensions. */
    fun publish(player: Player) {
        val item = player.currentMediaItem
        val song = item?.toSong()
        val duration = player.duration.takeIf { it > 0 } ?: 0L
        val queue = buildList {
            val count = player.mediaItemCount
            val index = player.currentMediaItemIndex
            val from = (index - QUEUE_BEFORE).coerceAtLeast(0)
            val to = minOf(count, from + QUEUE_WINDOW)
            for (i in from until to) {
                player.getMediaItemAt(i).toSong()?.let { add(trackInfo(it)) }
            }
        }
        ExtensionManager.onPlaybackSnapshot(
            PlaybackSnapshot(
                track = song?.let { trackInfo(it, duration) },
                isPlaying = player.isPlaying,
                positionMs = player.currentPosition.coerceAtLeast(0),
                durationMs = duration,
                state = when (player.playbackState) {
                    Player.STATE_IDLE -> "idle"
                    Player.STATE_BUFFERING -> "buffering"
                    Player.STATE_READY -> "ready"
                    Player.STATE_ENDED -> "ended"
                    else -> "idle"
                },
                queue = queue,
                queueIndex = player.currentMediaItemIndex,
            ),
        )
    }

    /**
     * Registers the control executor against the live session
     * player. [playerProvider] is read at call time, on the main
     * thread, so a crossfade handoff or service restart never
     * leaves extensions holding a dead player.
     */
    fun installControl(playerProvider: () -> Player?) {
        ExtensionManager.playbackControlHandler = { action, argumentMs ->
            runOnPlayerThread {
                val player = playerProvider() ?: return@runOnPlayerThread false
                if (player.mediaItemCount == 0 && action != "play") {
                    return@runOnPlayerThread false
                }
                when (action) {
                    "play" -> {
                        if (player.playbackState == Player.STATE_ENDED) {
                            player.seekTo(0L)
                        }
                        if (player.playbackState == Player.STATE_IDLE) {
                            player.prepare()
                        }
                        player.play()
                        true
                    }
                    "pause" -> {
                        player.pause()
                        true
                    }
                    "next" -> {
                        if (!player.hasNextMediaItem()) {
                            false
                        } else {
                            player.seekToNextMediaItem()
                            true
                        }
                    }
                    "previous" -> {
                        player.seekToPreviousMediaItem()
                        true
                    }
                    "seek" -> {
                        val target = argumentMs ?: return@runOnPlayerThread false
                        val duration = player.duration
                        player.seekTo(
                            if (duration > 0) {
                                target.coerceIn(0L, duration)
                            } else {
                                target.coerceAtLeast(0L)
                            },
                        )
                        true
                    }
                    else -> false
                }
            }
        }
    }

    /**
     * Player methods belong on the player's looper (main here). A
     * script thread waits, bounded: a wedged main thread is a
     * refused control, never a hung extension.
     */
    private fun runOnPlayerThread(block: () -> Boolean): Boolean {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return runCatching(block).getOrDefault(false)
        }
        var result = false
        val latch = CountDownLatch(1)
        Handler(Looper.getMainLooper()).post {
            result = runCatching(block).getOrDefault(false)
            latch.countDown()
        }
        return latch.await(CONTROL_TIMEOUT_MS, TimeUnit.MILLISECONDS) && result
    }

    private const val QUEUE_BEFORE = 5
    private const val QUEUE_WINDOW = 55
    private const val CONTROL_TIMEOUT_MS = 2_000L
}
