package com.music.bitchord

import android.util.Log
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Readiness gate for the deferred half of startup (Phase 5).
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
 * - Deferred on the `startup-init` thread: everything whose consumers read
 *   through a StateFlow (sources, extensions, recents, downloads, stats) and
 *   therefore tolerate the value arriving a beat after first frame.
 *
 * The one consumer that cannot tolerate a half-open store is playback
 * itself: [com.music.bitchord.playback.PlaybackService] reads the audio
 * cache, the source registry and the extension list as facts, not flows.
 * It calls [awaitDeferred] in `onCreate`. Since Phase 1 the service is not
 * started before the first play intent, so that wait is paid only by a
 * start that is about to play — where the old `join()` charged it to every
 * launch, UI or not. A media-button/widget cold start waits exactly as
 * long as it did before; a UI launch no longer does.
 */
object StartupInit {

    private val deferredDone = CountDownLatch(1)

    @Volatile
    var deferredComplete: Boolean = false
        private set

    /** Called once, from the deferred-init thread, in a `finally`. */
    fun markDeferredComplete() {
        deferredComplete = true
        deferredDone.countDown()
    }

    /**
     * Blocks the calling thread until deferred init has finished, but for
     * at most [timeoutMs]. Never call from the deferred-init thread itself,
     * and never from a path the first frame waits on — that would
     * re-create the old `join()`.
     *
     * The bound matters: the sole caller is PlaybackService.onCreate on
     * the main thread, where an unbounded wait on a wedged store open
     * would blow the foreground-service start deadline and ANR. On
     * timeout the caller proceeds anyway — the deferred stores publish
     * through StateFlows and tolerate arriving late, so playback starting
     * a beat before they land beats not starting at all.
     *
     * @return true if deferred init had finished (or finished in time).
     */
    fun awaitDeferred(timeoutMs: Long = DEFAULT_TIMEOUT_MS): Boolean {
        if (deferredComplete) return true
        val finished = try {
            deferredDone.await(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
        if (!finished) {
            Log.w(TAG, "Deferred startup init not finished after ${timeoutMs}ms; proceeding without it")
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
