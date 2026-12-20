package com.music.bitchord

import android.util.Log
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Readiness gates for the deferred half of startup (Phase 5).
 *
 * [BitChordApplication.onCreate] used to `join()` the background-init thread,
 * so the slowest opens at startup — the encrypted source/extension stores,
 * Downloads' JSON, the audio SimpleCache — all sat on the critical path to
 * first frame, including for service-only cold starts that never draw UI.
 *
 * The split now is:
 * - Synchronous in `onCreate`: only what the first frame, the first request,
 *   or an ordering constraint actually needs (settings/theme, the auth
 *   session and cookie, queue-restore prefs, platform hooks).
 * - Deferred, in parallel groups: everything whose consumers read through
 *   a StateFlow (recents, downloads, stats) and therefore tolerate the
 *   value arriving a beat after first frame.
 * - Playback-critical deferred: the audio cache, the source registry and
 *   the extension list. These open first, on their own prioritised thread,
 *   ahead of the merely-deferred groups.
 *
 * The one consumer that cannot tolerate a half-open store is playback
 * itself: [com.music.bitchord.playback.PlaybackService] reads the audio
 * cache, the source registry and the extension list as facts, not flows.
 * It calls [awaitDeferred] in `onCreate`, which waits only for that
 * playback-critical group — not for Downloads' JSON, listening stats or
 * anything else first play does not read. Since Phase 1 the service is
 * not started before the first play intent, so that wait is paid only by
 * a start that is about to play; a UI launch never pays it, and a
 * media-button/widget cold start now waits for the critical group alone
 * instead of the slowest deferred store.
 */
object StartupInit {

    private val playbackCriticalDone = CountDownLatch(1)
    private val deferredDone = CountDownLatch(1)

    @Volatile
    var playbackCriticalComplete: Boolean = false
        private set

    @Volatile
    var deferredComplete: Boolean = false
        private set

    /** Called once, from the playback-critical init thread, in a `finally`. */
    fun markPlaybackCriticalComplete() {
        playbackCriticalComplete = true
        playbackCriticalDone.countDown()
    }

    /** Called once, when every deferred group has finished, in a `finally`. */
    fun markDeferredComplete() {
        // The critical group is a subset of deferred init; completing the
        // whole implies it, so release both gates.
        markPlaybackCriticalComplete()
        deferredComplete = true
        deferredDone.countDown()
    }

    /**
     * Blocks the calling thread until the playback-critical deferred
     * stores (audio cache, source registry, extensions) have opened, but
     * for at most [timeoutMs]. This is the wait PlaybackService pays in
     * `onCreate`; it deliberately does not include the rest of deferred
     * init, whose consumers read through StateFlows. Never call from a
     * deferred-init thread itself, and never from a path the first frame
     * waits on — that would re-create the old `join()`.
     *
     * The bound matters: the sole caller is PlaybackService.onCreate on
     * the main thread, where an unbounded wait on a wedged store open
     * would blow the foreground-service start deadline and ANR. On
     * timeout the caller proceeds anyway — the deferred stores publish
     * through StateFlows and tolerate arriving late, so playback starting
     * a beat before they land beats not starting at all.
     *
     * @return true if the critical group had finished (or finished in time).
     */
    fun awaitDeferred(timeoutMs: Long = DEFAULT_TIMEOUT_MS): Boolean =
        await(playbackCriticalDone, playbackCriticalComplete, timeoutMs, "Playback-critical")

    /**
     * Blocks until all deferred init has finished. For work that genuinely
     * needs every deferred store (the startup lossless benchmark warms
     * addon sources); playback must use [awaitDeferred] instead.
     */
    fun awaitAllDeferred(timeoutMs: Long = DEFAULT_TIMEOUT_MS): Boolean =
        await(deferredDone, deferredComplete, timeoutMs, "Deferred")

    private fun await(
        latch: CountDownLatch,
        alreadyComplete: Boolean,
        timeoutMs: Long,
        label: String,
    ): Boolean {
        if (alreadyComplete) return true
        val finished = try {
            latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
        if (!finished) {
            Log.w(TAG, "$label startup init not finished after ${timeoutMs}ms; proceeding without it")
        }
        return finished
    }

    private const val TAG = "StartupInit"

    /**
     * Generous for a slow encrypted-store open, but well short of the
     * foreground-service start deadline: the sole caller waits on the
     * main thread in PlaybackService.onCreate and still has the rest of
     * that method (and its startForeground call) to get through after
     * this returns, so the wait must leave it headroom rather than
     * consume nearly the whole deadline itself.
     */
    private const val DEFAULT_TIMEOUT_MS = 3_000L
}
