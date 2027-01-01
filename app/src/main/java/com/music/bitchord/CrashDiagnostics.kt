package com.music.bitchord

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.util.Log
import com.music.bitchord.data.TrackLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * The diagnostics that survive the process (Honor Magic8 Pro audit, P1-1).
 *
 * Before this, a hang-then-kick-out left nothing behind: no uncaught
 * handler, no crash file, no [ApplicationExitInfo] readback, and TrackLog
 * is in-memory and dies with the process — so ANR, Java crash and native
 * death were indistinguishable from a user report.
 *
 * Three pieces, all best-effort and none of them allowed to crash:
 *  - [install] chains an uncaught-exception handler that synchronously
 *    writes the stack plus the tail of TrackLog to
 *    `filesDir/crash/last-crash.txt`, then hands off to the previous
 *    handler so the system crash flow is unchanged.
 *  - [capturePreviousExit] (API 30+) reads the system's own record of why
 *    the previous process died and persists it to
 *    `filesDir/crash/last-exit.txt`. This is the only piece that can name
 *    an ANR or a native crash, neither of which reaches a Java handler.
 *  - [handler] is the shared coroutine containment: one
 *    [CoroutineExceptionHandler] for app scopes that logs and appends to
 *    `filesDir/crash/contained.txt` instead of letting a background
 *    failure reach the default handler and kill playback. Cancellation
 *    is control flow and is never recorded or swallowed.
 *
 * No user-facing strings: the files are for a diagnostics copy/logcat,
 * surfaced by log line on the next launch.
 */
object CrashDiagnostics {

    private const val TAG = "CrashDiagnostics"
    private const val DIR_NAME = "crash"
    private const val CRASH_FILE = "last-crash.txt"
    private const val EXIT_FILE = "last-exit.txt"
    private const val CONTAINED_FILE = "contained.txt"

    /** Bounded so a crash loop cannot fill filesDir. */
    internal const val MAX_REPORT_CHARS = 64 * 1024
    internal const val MAX_CONTAINED_CHARS = 32 * 1024
    private const val TRACK_LOG_TAIL_LINES = 120

    @Volatile
    private var crashDir: File? = null

    @Volatile
    private var installed = false

    /**
     * Contained-failure appends run here, never on the caller's thread:
     * a handler firing on Main must not add disk IO to the frame that
     * just failed. Daemon so it never holds the process open.
     */
    private val writer = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "crash-diagnostics").apply { isDaemon = true }
    }

    /**
     * Installs the uncaught handler. Call first thing in
     * [BitChordApplication.onCreate] so even a startup crash is recorded.
     * Idempotent; never throws.
     */
    fun install(context: Context) {
        if (installed) return
        installed = true
        runCatching {
            crashDir = File(context.applicationContext.filesDir, DIR_NAME)
        }
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            // The handler itself must never crash: a throw here would
            // replace the real crash with ours and lose both.
            runCatching { writeCrash(thread.name, error) }
            // Chain: the system handler owns the crash dialog, the
            // tombstone and the process teardown. Swallowing here would
            // leave a zombie process instead of a recorded crash.
            if (previous != null) {
                previous.uncaughtException(thread, error)
            } else {
                Log.e(TAG, "uncaught on ${thread.name}", error)
            }
        }
    }

    private fun writeCrash(threadName: String, error: Throwable) {
        val dir = crashDir ?: return
        val report = formatCrashReport(
            threadName = threadName,
            error = error,
            trackLogTail = runCatching { TrackLog.recentLines(TRACK_LOG_TAIL_LINES) }
                .getOrDefault(emptyList()),
            timestampMs = System.currentTimeMillis(),
        )
        writeBounded(File(dir, CRASH_FILE), report, MAX_REPORT_CHARS)
    }

    /**
     * Reads why the previous process exited (API 30+) and persists the
     * newest record. Call off the main thread; never throws. A record
     * already persisted (same timestamp) is left alone so repeated
     * launches do not churn the file, and the log line names the reason
     * either way — that line is what a user-shared logcat carries.
     */
    fun capturePreviousExit(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        runCatching {
            val app = context.applicationContext
            val dir = crashDir ?: File(app.filesDir, DIR_NAME).also { crashDir = it }
            val manager = app.getSystemService(ActivityManager::class.java) ?: return
            val exits = manager.getHistoricalProcessExitReasons(app.packageName, 0, 5)
            val newest = exits.maxByOrNull { it.timestamp } ?: return
            Log.i(
                TAG,
                "previous exit: ${exitReasonLabel(newest.reason)} " +
                    "status=${newest.status} at=${newest.timestamp} " +
                    "description=${newest.description}",
            )
            val file = File(dir, EXIT_FILE)
            val already = runCatching {
                file.takeIf { it.isFile }?.readLines()?.firstOrNull()
                    ?.substringAfter("timestampMs=", "")?.toLongOrNull()
            }.getOrNull()
            if (!shouldRecordExit(already, newest.timestamp)) return
            val trace = runCatching {
                newest.traceInputStream?.use { input ->
                    val buffer = ByteArray(MAX_REPORT_CHARS / 2)
                    var read = 0
                    while (read < buffer.size) {
                        val chunk = input.read(buffer, read, buffer.size - read)
                        if (chunk <= 0) break
                        read += chunk
                    }
                    String(buffer, 0, read, Charsets.UTF_8)
                }
            }.getOrNull()
            writeBounded(
                file,
                formatExitReport(
                    reason = newest.reason,
                    status = newest.status,
                    timestampMs = newest.timestamp,
                    description = newest.description,
                    importance = newest.importance,
                    pssKb = newest.pss,
                    rssKb = newest.rss,
                    trace = trace,
                ),
                MAX_REPORT_CHARS,
            )
        }.onFailure { error ->
            Log.w(TAG, "previous-exit capture failed", error)
        }
    }

    /**
     * The shared containment handler for app scopes. [label] names the
     * scope in the log and the contained file so a report says which
     * subsystem failed, not just that something did.
     */
    fun handler(label: String): CoroutineExceptionHandler =
        CoroutineExceptionHandler { _, error -> recordContained(label, error) }

    /**
     * Records one contained background failure: TrackLog immediately
     * (so a copied log carries it), the contained file on the writer
     * thread. Cancellation is never recorded. Never throws.
     */
    fun recordContained(label: String, error: Throwable) {
        if (error is CancellationException) return
        runCatching { TrackLog.w(TAG, "contained failure in $label", error) }
        val dir = crashDir ?: return
        runCatching {
            writer.execute {
                runCatching {
                    appendBounded(
                        File(dir, CONTAINED_FILE),
                        formatCrashReport(label, error, emptyList(), System.currentTimeMillis()),
                        MAX_CONTAINED_CHARS,
                    )
                }
            }
        }
    }

    /**
     * The stored diagnostics as one shareable report, or null when
     * nothing was ever recorded. Read off the main thread. This is
     * what Settings copies so a hang/auto-exit report carries the
     * actual exit reason instead of restarting the guessing.
     */
    fun readReport(context: Context): String? = runCatching {
        val dir = crashDir ?: File(context.applicationContext.filesDir, DIR_NAME)
        val parts = listOf(EXIT_FILE, CRASH_FILE, CONTAINED_FILE).mapNotNull { name ->
            File(dir, name).takeIf { it.isFile && it.length() > 0L }
                ?.readText()?.take(MAX_REPORT_CHARS)
                ?.let { "== $name ==\n$it" }
        }
        parts.takeIf { it.isNotEmpty() }?.joinToString("\n\n")
    }.getOrNull()

    // ── Pure formatting / decisions (unit-tested) ─────────────────────

    internal fun formatCrashReport(
        threadName: String,
        error: Throwable,
        trackLogTail: List<String>,
        timestampMs: Long,
    ): String = buildString {
        appendLine("timestampMs=$timestampMs")
        appendLine("time=${formatTime(timestampMs)}")
        appendLine("thread=$threadName")
        appendLine("error=${error.javaClass.name}: ${error.message}")
        appendLine(error.stackTraceToString())
        if (trackLogTail.isNotEmpty()) {
            appendLine("--- TrackLog tail (${trackLogTail.size} lines) ---")
            trackLogTail.forEach { appendLine(it) }
        }
    }

    internal fun formatExitReport(
        reason: Int,
        status: Int,
        timestampMs: Long,
        description: String?,
        importance: Int,
        pssKb: Long,
        rssKb: Long,
        trace: String?,
    ): String = buildString {
        appendLine("timestampMs=$timestampMs")
        appendLine("time=${formatTime(timestampMs)}")
        appendLine("reason=${exitReasonLabel(reason)} ($reason)")
        appendLine("status=$status")
        appendLine("importance=$importance")
        appendLine("pssKb=$pssKb rssKb=$rssKb")
        appendLine("description=${description.orEmpty()}")
        if (!trace.isNullOrBlank()) {
            appendLine("--- trace ---")
            appendLine(trace)
        }
    }

    /** [ApplicationExitInfo] reason codes, named; unknown codes stay numeric. */
    internal fun exitReasonLabel(reason: Int): String = when (reason) {
        0 -> "REASON_UNKNOWN"
        1 -> "REASON_EXIT_SELF"
        2 -> "REASON_SIGNALED"
        3 -> "REASON_LOW_MEMORY"
        4 -> "REASON_CRASH"
        5 -> "REASON_CRASH_NATIVE"
        6 -> "REASON_ANR"
        7 -> "REASON_INITIALIZATION_FAILURE"
        8 -> "REASON_PERMISSION_CHANGE"
        9 -> "REASON_EXCESSIVE_RESOURCE_USAGE"
        10 -> "REASON_USER_REQUESTED"
        11 -> "REASON_USER_STOPPED"
        12 -> "REASON_DEPENDENCY_DIED"
        13 -> "REASON_OTHER"
        14 -> "REASON_FREEZER"
        15 -> "REASON_PACKAGE_STATE_CHANGE"
        16 -> "REASON_PACKAGE_UPDATED"
        else -> "REASON_$reason"
    }

    /** A newer exit replaces the persisted one; the same or older does not. */
    internal fun shouldRecordExit(persistedTimestampMs: Long?, candidateTimestampMs: Long): Boolean =
        candidateTimestampMs > 0L &&
            (persistedTimestampMs == null || candidateTimestampMs > persistedTimestampMs)

    /** Keeps the head of a report (the stack) within [maxChars]. */
    internal fun truncateReport(text: String, maxChars: Int): String =
        if (text.length <= maxChars) {
            text
        } else {
            text.take(maxChars) + "\n…(truncated ${text.length - maxChars} chars)\n"
        }

    private fun formatTime(timestampMs: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date(timestampMs))

    private fun writeBounded(file: File, text: String, maxChars: Int) {
        file.parentFile?.mkdirs()
        file.writeText(truncateReport(text, maxChars))
    }

    /**
     * Appends [text], then trims from the head so the file stays within
     * [maxChars] with the newest failures kept. Runs on [writer] only.
     */
    private fun appendBounded(file: File, text: String, maxChars: Int) {
        file.parentFile?.mkdirs()
        val existing = if (file.isFile) file.readText() else ""
        val combined = existing + text + "\n"
        file.writeText(
            if (combined.length <= maxChars) combined else combined.takeLast(maxChars),
        )
    }
}
