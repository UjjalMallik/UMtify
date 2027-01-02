package com.music.bitchord.data.innertube

/**
 * When YouTube may be asked for its Premium audio rungs, and what counts as
 * proof the signed-in account has them.
 *
 * The ~256 kbps rungs — itag 774 Opus (VBR, so it measures 256-301 and a
 * 265 reading is that rung, not a different one) and itag 141 AAC — are
 * offered by the server only to a signed-in Premium account. A free or
 * anonymous ask tops out at itag 251 Opus (~141 measured) with itag 140
 * AAC (~128) behind it, and no client choice changes that. So the ask is
 * gated three ways: the listener declared Premium (or a Premium rung was
 * actually seen for this account — [isPremiumEvidence]), a session cookie
 * exists to ask with, and the quality ceiling in force can hold the rung.
 * The ceiling is what keeps Data Saver honest: Medium (160) and Low (64)
 * never ask, so they keep landing on 251/140 however the toggle sits,
 * while High and Lossless on either connection carry a ceiling far past
 * [PREMIUM_MIN_CEILING_KBPS] and may ask.
 *
 * A wrong declaration costs one signed-in ask that comes back with the
 * free ladder; the resolver then plays 251 exactly as it would have, and
 * a failed signed-in ask falls back to the ordinary anonymous one.
 * Playback never waits on Premium being real.
 */
object YoutubePremiumPolicy {

    /** The lowest ceiling that may hold a Premium rung. The picker asks at exactly this. */
    const val PREMIUM_MIN_CEILING_KBPS = 256

    /**
     * The highest measured rate still accepted as the 774 VBR rung under a
     * [PREMIUM_MIN_CEILING_KBPS] ceiling. 774 is nominally 256 but VBR, so
     * a strict ceiling check would refuse the very rung the ask exists
     * for whenever it measures 265; past this it is some other format
     * (a surround or spatial copy) and the ceiling applies as written.
     */
    const val PREMIUM_VBR_MAX_KBPS = 320

    /** Whether this ask may go out as a signed-in Premium HIGH ask. */
    fun premiumAsk(
        declared: Boolean,
        evidenceSeen: Boolean,
        signedIn: Boolean,
        maxKbps: Int,
    ): Boolean = (declared || evidenceSeen) && signedIn && maxKbps >= PREMIUM_MIN_CEILING_KBPS

    /**
     * Whether a found rung fits the ceiling in force. The one widening is
     * the Premium VBR allowance above; everything else is the ceiling as
     * written, so a capped connection is never handed a rung it capped
     * itself against. An unstated rate (0) is not evidence of excess.
     */
    fun acceptsKbps(foundKbps: Int, maxKbps: Int, premium: Boolean): Boolean =
        foundKbps <= 0 ||
            foundKbps <= maxKbps ||
            (premium && maxKbps >= PREMIUM_MIN_CEILING_KBPS && foundKbps <= PREMIUM_VBR_MAX_KBPS)

    /**
     * Whether a found rung proves the account is Premium: the two rungs
     * only Premium is offered, or any rate no free ladder reaches (251
     * tops out near 160, so 200 cannot be a free rung misread).
     */
    fun isPremiumEvidence(itag: Int?, kbps: Int): Boolean =
        itag == 774 || itag == 141 || kbps >= 200

    /**
     * The preference order between two found rungs, best first:
     * 774 Opus, then 141 AAC, then the free ladder 251 over 140. Anything
     * unlisted ranks by rate behind those four. Lower is better.
     */
    fun preferenceRank(itag: Int?, kbps: Int): Int = when (itag) {
        774 -> 0
        141 -> 1
        251 -> 2
        140 -> 3
        else -> 100 - kbps.coerceIn(0, 99)
    }

    /**
     * Whether a Premium ask came back with a rung weak enough that the
     * ordinary ask is worth trying beside it: an AAC-only answer at the
     * free 140 rate (or anything under it) on an Opus ask, where the
     * anonymous ladder would likely have offered 251. A 251 answer is
     * the free account's stable best and is accepted as-is — asking
     * again anonymously for every track is how a wrong toggle would
     * tax every play. An M4A ask expects 140 when 141 is absent, so it
     * is never weak on that account.
     */
    fun isWeakPremiumResult(kbps: Int, mimeType: String, requireM4a: Boolean): Boolean {
        if (requireM4a) return false
        if (kbps in 1 until 128) return true
        return kbps in 1..128 && ("mp4" in mimeType || "m4a" in mimeType)
    }

    /**
     * The resolved-URL cache key. Premium state and the ceiling both
     * belong in it: a 251 minted while the toggle was off must not be
     * served to a Premium play, a 774 minted under High must not leak
     * into a Data Saver play, and the reverse of each. The videoId
     * leads so the key still names its track.
     */
    fun cacheKey(videoId: String, premium: Boolean, maxKbps: Int): String =
        "$videoId|ytp=${if (premium) 1 else 0}|c=$maxKbps"

    /** The itag a googlevideo URL names, or null when it names none. */
    fun itagOf(url: String): Int? = queryValue(url, "itag")?.toIntOrNull()

    /**
     * Whether [url] is a dynamic-range-compression copy. DRC renditions
     * share their rung's itag and are marked in the URL; they are the
     * flattened copy made for noisy rooms, never the rung to keep when
     * the plain one exists.
     */
    fun isDrc(url: String): Boolean = queryValue(url, "drc") == "1"

    private fun queryValue(url: String, name: String): String? {
        val query = url.substringAfter('?', missingDelimiterValue = "")
        if (query.isEmpty()) return null
        for (pair in query.substringBefore('#').split('&')) {
            val eq = pair.indexOf('=')
            if (eq > 0 && pair.substring(0, eq) == name) return pair.substring(eq + 1)
        }
        return null
    }
}
