package com.music.bitchord.data.sources.module

import java.io.ByteArrayOutputStream
import java.io.InputStream

/**
 * Checkout lifecycle for one module's QuickJS engine pool.
 *
 * Eviction used to close every engine of the LRU module,
 * including engines a caller was inside at that moment — a
 * native use-after-close shape. This state machine is the
 * refcount that prevents it: an engine is only ever closed
 * while nobody holds it. Idle engines are closed by whoever
 * retires the pool (they drain the free list); a checked-out
 * engine is closed by its holder on check-in instead of
 * returning to circulation; and no new checkout is granted
 * once the pool is retired, so a caller that fetched the pool
 * just before eviction fails cleanly instead of receiving a
 * closed interpreter.
 *
 * Pure and Android-free so the eviction race is unit-testable
 * without a native QuickJS library.
 */
internal class EnginePoolLifecycle {
    private var retired = false
    private var checkedOut = 0

    /** Grants one checkout, or false when the pool is retired. */
    @Synchronized
    fun tryCheckout(): Boolean {
        if (retired) return false
        checkedOut++
        return true
    }

    /**
     * Returns one checkout. True means the pool was retired
     * while this engine was out, so the caller must close this
     * engine rather than returning it to the free list.
     */
    @Synchronized
    fun checkin(): Boolean {
        if (checkedOut > 0) checkedOut--
        return retired
    }

    /** Marks the pool retired; idempotent. */
    @Synchronized
    fun retire() {
        retired = true
    }

    @Synchronized
    fun isRetired(): Boolean = retired

    @Synchronized
    fun checkedOutCount(): Int = checkedOut
}

/**
 * Body cap for module `fetch`, mirroring the extension host's
 * BasicHttp limit (5 MB). The QuickJS fetch binding used to
 * read the whole body unbounded (`ResponseBody.bytes()`), so
 * one hostile or broken module endpoint could OOM the process
 * with a single response — and the body is then copied again
 * as text and again as base64 for the JS side.
 */
internal object FetchBodyCap {
    /** Mirrors BasicHttp.MAX_BODY. */
    const val MAX_BODY_BYTES: Int = 5 * 1024 * 1024

    /**
     * Reads at most [maxBytes] from [input]. Returns the bytes,
     * or null when the body is larger than the cap — the
     * caller answers 413, the same shape BasicHttp returns for
     * an oversize body, instead of throwing into module code.
     * A body of exactly [maxBytes] is accepted.
     */
    fun readCapped(input: InputStream, maxBytes: Int = MAX_BODY_BYTES): ByteArray? {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            if (out.size() + read > maxBytes) return null
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }
}
