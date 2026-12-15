package com.music.bitchord

import java.util.concurrent.CountDownLatch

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
     * Blocks the calling thread until deferred init has finished. Never
     * call from the deferred-init thread itself, and never from a path the
     * first frame waits on — that would re-create the old `join()`.
     */
    fun awaitDeferred() {
        if (!deferredComplete) deferredDone.await()
    }
}
