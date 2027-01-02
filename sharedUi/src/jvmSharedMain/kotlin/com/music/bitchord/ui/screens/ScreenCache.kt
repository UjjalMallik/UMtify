package com.music.bitchord.ui.screens

/**
 * One-slot stale-while-revalidate cache for a top-level screen, keyed by
 * the identity the data belongs to (account + profile, or signed-out).
 *
 * The slot outlives composition (tab switches dispose the screen), which
 * is the point — but an unkeyed slot also outlived an account switch, so
 * the previous account's Home/Library shelves rendered under the new
 * account until the fresh page landed. A read for any other identity is
 * a miss, and writing under a new identity evicts the old entry, so one
 * account's shelves can never be served to another.
 */
internal class IdentityKeyedCache<T> {
    private var identity: String? = null
    private var value: T? = null

    fun put(identity: String, value: T) {
        this.identity = identity
        this.value = value
    }

    fun get(identity: String): T? = if (this.identity == identity) value else null

    fun clear() {
        identity = null
        value = null
    }
}
