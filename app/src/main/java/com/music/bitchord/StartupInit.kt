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
 * Playback used to wait for that group in
 * [com.music.bitchord.playback.PlaybackService.onCreate] via
 * [awaitDeferred] — a latch wait of up to 3 s on the main thread at the
 * exact moment of the first play tap, which the Honor Magic8 Pro audit
 * ranked the strongest hang-then-kick-out hypothesis (P0). It no longer
 * blocks: the service checks [isPlaybackCriticalReady], proceeds
 * degraded when the group is still opening (the audio cache streams
 * straight through until it lands and picks the cache up for new data
 * sources; source/extension lists publish through StateFlows and are
 * read as facts only at resolve time, by which point a just-opened
 * store is in hand), and the wait itself happens on a background thread
 * purely to log how long degraded mode lasted. [awaitDeferred] remains
 * for background callers that genuinely need the group finished.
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
     * for at most [timeoutMs]. Background callers only: never from the
     * main thread, a deferred-init thread itself, or any path first
     * play or first frame waits on — that would re-create the old
     * `join()`. PlaybackService checks [isPlaybackCriticalReady]
     * instead and proceeds degraded.
     *
     * @return true if the critical group had finished (or finished in time).
     */
    /**
     * Non-blocking readiness check for the playback-critical group.
     * This is what PlaybackService.onCreate consults: first play must
     * never park the main thread on a latch (see the class doc).
     */
    fun isPlaybackCriticalReady(): Boolean = playbackCriticalComplete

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

    /** Generous for a slow encrypted-store open; background waits only. */
    private const val DEFAULT_TIMEOUT_MS = 3_000L
}
