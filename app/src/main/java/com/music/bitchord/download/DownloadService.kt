package com.music.bitchord.download

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.music.bitchord.CrashDiagnostics
import com.music.bitchord.R
import com.music.bitchord.data.DebugLog as Log
import com.music.bitchord.data.model.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Keeps the process alive while the download queue drains, and says so.
 *
 * A download is the one thing this app does that a user starts and then leaves:
 * they tap it and put the phone in a pocket. A coroutine on a ViewModel scope
 * would be killed the moment the activity goes, and a plain background service
 * on a modern Android is killed almost as fast — so this is a foreground
 * service, which is also the only honest arrangement, since a notification is
 * exactly what the user should get for work happening out of sight.
 *
 * It owns no state. The queue and everything known about it live in
 * [Downloads]; this drives that queue and reflects it into a notification, and
 * stops itself the moment there is nothing left to do.
 */
class DownloadService : Service() {

    private val scope = CoroutineScope(
        Dispatchers.Main.immediate + SupervisorJob() +
            CrashDiagnostics.handler("DownloadService"),
    )

    private var drain: Job? = null
    private var notifier: Job? = null

    /**
     * The most recent start request this instance has handled, so [shutdown]
     * can stop by id: an enqueue that landed after the drain decided the
     * queue was empty carries a newer startId, and `stopSelfResult(lastStartId)`
     * then refuses to stop — the newer [onStartCommand] promotes and drains
     * instead of the stop stranding its pending track.
     */
    private var lastStartId: Int = 0

    /** What the notification is currently about. */
    @Volatile
    private var current: Song? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        // Must happen within a few seconds of the start request whatever the
        // intent turns out to be, the cancel below included — a service started
        // with startForegroundService and never promoted takes the app down
        // with it. Promotion itself can be refused (the dataSync quota is
        // spent, a background-start restriction bites): that must not crash
        // the app, and the queue cannot run without the foreground service,
        // so cancel it visibly — rows cleared, not stranded on "Queued" —
        // and stop.
        try {
            promote()
        } catch (e: Exception) {
            Log.w(TAG, "could not promote download service; cancelling queue", e)
            Downloads.active.value.keys.toList().forEach(Downloads::cancel)
            shutdown(stopWork = true, forceStop = true)
            return START_NOT_STICKY
        }

        if (intent?.action == ACTION_CANCEL_ALL) {
            Downloads.active.value.keys.toList().forEach(Downloads::cancel)
            shutdown(stopWork = true)
            return START_NOT_STICKY
        }

        if (drain?.isActive != true) {
            drain = scope.launch {
                var cancelled = false
                try {
                    drainQueue()
                } catch (error: kotlinx.coroutines.CancellationException) {
                    // A deliberate stop already owns shutdown; running it
                    // here could relaunch the drain it just cancelled.
                    cancelled = true
                    throw error
                } finally {
                    // Not shutdown(stopWork = true): this is the drain
                    // coroutine, and cancelling its own job here would be
                    // cancelling itself. In finally so a drain failure
                    // (contained by the scope handler) still takes the
                    // foreground service down instead of stranding it.
                    if (!cancelled) shutdown(stopWork = false)
                }
            }
        }
        if (notifier?.isActive != true) {
            notifier = scope.launch { reflectProgress() }
        }
        // Not sticky: a queue is a list of things asked for in a session, and
        // reviving the service without one would put up a notification about
        // nothing.
        return START_NOT_STICKY
    }

    /**
     * The system is taking the foreground service away: on API 35+ a
     * `dataSync` service gets a bounded budget per day, and this is the
     * warning that it is spent. Not stopping here is an ANR/crash, and
     * stopping without touching the queue would strand every row on
     * "Queued"/"Running" with nothing driving it — so cancel the queue the
     * same visible way the notification's Cancel action does, drop the
     * notification, and stop.
     *
     * This two-argument overload is the only `Service.onTimeout` there is
     * (added API 35; the one-argument form belongs to other classes).
     * Declaring it is safe on older runtimes: it compiles against
     * compileSdk 37 and is simply never called below API 35.
     */
    @androidx.annotation.RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w(TAG, "foreground service timed out (type $fgsType); cancelling queue")
        Downloads.active.value.keys.toList().forEach(Downloads::cancel)
        shutdown(stopWork = true, forceStop = true)
        super.onTimeout(startId, fgsType)
    }

    /**
     * [WORKERS] tracks at a time, each pulling from the same queue.
     *
     * This used to be one, on the reasoning that these are ranged fetches
     * already served at line rate and two at once would finish neither sooner.
     * That reasoning was about the *transfer*, and the transfer turned out to
     * be the small half. Working out where a lossless track's bytes come from
     * — a search across every module in the index, then a stream endpoint
     * opened against the winner, then another when that one answers with a
     * lossy copy — is tens of seconds a track, and none of it is bandwidth. On
     * a 300-track queue drained one at a time, that is a connection sitting
     * idle for the great majority of the run: measured at ~19s a track against
     * a few seconds of actual transfer.
     *
     * It is latency, so the answer is overlap. Four in flight means four
     * lookups outstanding at once, and the module engines they land on are
     * pooled to match — see `QuickJsExecutor.ENGINES_PER_MODULE`, without which
     * this would be four workers taking turns on one interpreter and no faster
     * than one.
     *
     * A worker that finds the queue empty waits [IDLE_GRACE_MS] before giving
     * up rather than exiting on the spot. The queue is filled by a loop of
     * [Downloads.enqueue] calls and the first of them is what starts this
     * service, so at the moment the workers spin up there may be exactly one
     * track in it — and workers that took "empty" for "finished" would leave a
     * 300-track download being drained by however many happened to win that
     * race.
     */
    private suspend fun drainQueue() = coroutineScope {
        repeat(WORKERS) { launch { work() } }
    }

    private suspend fun work() {
        var idleFor = 0L
        while (true) {
            val song = Downloads.takeNext()
            if (song == null) {
                // Nothing to take, but something may still be arriving — or
                // another worker may fail a track back into view. Only a queue
                // that stays empty, with nothing else in flight, is finished.
                if (idleFor >= IDLE_GRACE_MS && !Downloads.busy()) return
                delay(IDLE_POLL_MS)
                idleFor += IDLE_POLL_MS
                continue
            }
            idleFor = 0L
            current = song
            postNotification()

            // Its own job, so one track can be cancelled out from under the
            // loop without taking the rest of the queue with it.
            val job = scope.launch { Downloads.run(this@DownloadService, song) }
            Downloads.onRunning(song.videoId, job)
            job.join()
            Downloads.onIdle(song.videoId)
        }
    }

    /** Repost as the running track advances, slowly enough not to thrash the shade. */
    private suspend fun reflectProgress() {
        Downloads.active.collect {
            postNotification()
            delay(PROGRESS_REFRESH_MS)
        }
    }

    private fun shutdown(stopWork: Boolean, forceStop: Boolean = false) {
        // The drain finishing is not proof the queue is empty: an enqueue
        // can land after the workers gave up but before this runs, and its
        // onStartCommand found drain still set and launched nothing.
        // Recheck, and if there is work, drain it instead of stopping and
        // stranding it. (A deliberate stop — cancel, timeout, promotion
        // refused — has already emptied the queue and skips this.)
        if (!stopWork && Downloads.busy()) {
            drain = scope.launch {
                var cancelled = false
                try {
                    drainQueue()
                } catch (error: kotlinx.coroutines.CancellationException) {
                    cancelled = true
                    throw error
                } finally {
                    if (!cancelled) shutdown(stopWork = false)
                }
            }
            if (notifier?.isActive != true) {
                notifier = scope.launch { reflectProgress() }
            }
            postNotification()
            return
        }
        if (stopWork) drain?.cancel()
        notifier?.cancel()
        drain = null
        notifier = null
        // Stop by startId unless forced: if a newer start request is
        // already in flight (an enqueue racing this shutdown), stopSelf
        // refuses and that request's onStartCommand promotes and drains.
        var stopping = true
        if (forceStop) {
            stopSelf()
        } else {
            stopping = stopSelfResult(lastStartId)
        }
        if (stopping) stopForeground(STOP_FOREGROUND_REMOVE)
    }

    override fun onDestroy() {
        scope.cancel()
        Downloads.onStopped()
        super.onDestroy()
    }

    // ---- Notification -------------------------------------------------------

    private fun promote() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun postNotification() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        runCatching { manager.notify(NOTIFICATION_ID, buildNotification()) }
    }

    private fun buildNotification(): Notification {
        val active = Downloads.active.value
        val runningStates = active.values.filterIsInstance<DownloadState.Running>()
        val waiting = active.count { it.value is DownloadState.Queued }

        // Several tracks are in flight, so the bar is the average across them
        // rather than any one track's — a bar that jumped backwards every time
        // a different worker happened to report last would be worse than no bar.
        val percent = runningStates
            .takeIf { it.isNotEmpty() }
            ?.let { states -> states.sumOf { it.fraction.toDouble() } / states.size }
            ?.times(100)?.toInt()
            ?: 0

        val song = current
        val title = when {
            runningStates.size > 1 -> "Downloading ${runningStates.size} songs"
            else -> song?.title ?: "Downloading"
        }
        val text = when {
            runningStates.size > 1 && waiting > 0 -> "$waiting more queued"
            runningStates.size > 1 -> song?.title.orEmpty()
            song == null -> "Starting"
            waiting > 0 -> "${song.artist} · $waiting more queued"
            else -> song.artist
        }

        // getForegroundService, not getService: a plain service start from
        // the notification is a background start on modern Android and can
        // be refused, leaving Cancel dead. The foreground variant is always
        // delivered, and onStartCommand promotes before it acts on the
        // cancel, which is what that variant requires. (API 26+, and so is
        // minSdk.)
        val cancel = PendingIntent.getForegroundService(
            this,
            0,
            Intent(this, DownloadService::class.java).setAction(ACTION_CANCEL_ALL),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_logo)
            .setContentTitle(title)
            .setContentText(text)
            // Indeterminate until something has a length to measure against.
            .setProgress(100, percent, runningStates.isEmpty())
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(0, "Cancel", cancel)
            .build()
    }

    private fun createChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                "Downloads",
                // Progress, not news. It belongs in the shade without a sound
                // or a heads-up every time a track finishes.
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Songs being saved to your Music folder"
                setShowBadge(false)
            },
        )
    }

    private companion object {
        const val TAG = "UMtify"

        const val CHANNEL_ID = "downloads"

        /** Distinct from playback's, which Media3 owns. */
        const val NOTIFICATION_ID = 0x8175

        const val ACTION_CANCEL_ALL = "com.music.bitchord.download.CANCEL_ALL"

        /** Four updates a second is smooth; the shade coalesces anything faster anyway. */
        const val PROGRESS_REFRESH_MS = 250L

        /**
         * How many tracks are fetched at once.
         *
         * Sized against what is actually scarce. Bandwidth is not: four
         * lossless tracks at once is comfortably inside a home connection, and
         * the transfers were never the bottleneck. Lookup latency is, and four
         * is where the module engines stop being the limit — the pool behind
         * them is three deep per module, so a fifth worker would mostly be
         * queueing for an interpreter rather than resolving anything. It is
         * also the point past which a failure gets hard to read: eight rows
         * moving at once is a wall of text, not a download.
         */
        const val WORKERS = 4

        /**
         * How long a worker keeps looking at an empty queue before it accepts
         * the queue is empty.
         *
         * The window this covers is the start: the first [Downloads.enqueue] is
         * what starts this service, and the other 371 land over the following
         * moments. Workers that spun up in that gap and took an empty queue for
         * a finished one would leave the whole batch to whoever won the race.
         */
        const val IDLE_GRACE_MS = 2_000L

        const val IDLE_POLL_MS = 100L
    }
}
