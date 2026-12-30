package com.music.bitchord.data

/**
 * Pure decisions for search authentication, refusals and retries.
 *
 * Search has two modes. An explicit keyboard submission is authenticated so
 * YouTube Music records it in the account history; picking a suggestion or
 * history row is anonymous so it does not. The bug this policy exists to
 * prevent: a filter-tab switch silently downgraded an authenticated search
 * to anonymous, anonymous Albums/Playlists were refused with HTTP 401/403,
 * and the error told a signed-in listener to sign in again.
 *
 * Everything here is a function of its inputs so the refusal matrix can be
 * unit-tested without a network, a cookie or Android.
 */
object SearchAuthPolicy {

    /** How a search failure presented. [REFUSED] is the in-body refusal. */
    enum class FailureKind { UNAUTHORIZED, FORBIDDEN, REFUSED, OTHER }

    /** Which user-facing error a failure honestly maps to. */
    enum class ErrorKind { SIGN_IN_AGAIN, GENERIC_REFUSAL, OTHER }

    private val HTTP_REFUSAL_STATUS = Regex("""\b(401|403)\b""")

    /** The HTTP refusal status named in [message], or null. */
    fun httpStatus(message: String?): Int? =
        message?.let { HTTP_REFUSAL_STATUS.find(it)?.groupValues?.get(1)?.toIntOrNull() }

    fun failureKind(message: String?, refused: Boolean = false): FailureKind = when {
        refused -> FailureKind.REFUSED
        httpStatus(message) == 401 -> FailureKind.UNAUTHORIZED
        httpStatus(message) == 403 -> FailureKind.FORBIDDEN
        else -> FailureKind.OTHER
    }

    /** Whether [message] reads as the server rejecting the request. */
    fun isRejected(message: String?, refused: Boolean = false): Boolean =
        refused || httpStatus(message) != null ||
            message?.contains("rejected", ignoreCase = true) == true

    /**
     * The one authenticated retry: a search the user themselves asked for,
     * run anonymously, refused, with a session cookie available to retry
     * under. Background shelves and other catalogue lookups pass
     * [userInitiated] false and never upgrade themselves to authenticated —
     * that would write queries the user never typed into their history.
     */
    fun shouldRetryAuthenticated(
        anonymous: Boolean,
        userInitiated: Boolean,
        hasCookie: Boolean,
        kind: FailureKind,
    ): Boolean =
        anonymous && userInitiated && hasCookie && kind != FailureKind.OTHER

    /**
     * An HTTP refusal is how a burned visitor id presents when it does not
     * come back as an in-body refusal, so it earns the same single
     * rotate-and-retry. Anything else is not the visitor id's fault.
     */
    fun shouldRotateVisitorOnHttpFailure(message: String?): Boolean =
        httpStatus(message) != null

    /**
     * Refreshing the session scope only helps a request that carried the
     * session. For an anonymous search it changed nothing and the identical
     * anonymous request was repeated to the identical refusal.
     * [anonymous] null is a non-search call, which keeps the old behaviour.
     */
    fun shouldRefreshScope(
        anonymous: Boolean?,
        rejected: Boolean,
        hasCookie: Boolean,
    ): Boolean = rejected && hasCookie && anonymous != true

    /**
     * "Sign in again" is only honest for an authenticated 401 with a cookie
     * actually in play. An anonymous refusal, a 403, or an in-body refusal
     * says nothing about the listener's sign-in, so it gets the generic
     * refusal wording instead.
     */
    fun errorKind(
        anonymous: Boolean,
        hasCookie: Boolean,
        kind: FailureKind,
    ): ErrorKind = when {
        kind == FailureKind.UNAUTHORIZED && !anonymous && hasCookie ->
            ErrorKind.SIGN_IN_AGAIN
        kind != FailureKind.OTHER -> ErrorKind.GENERIC_REFUSAL
        else -> ErrorKind.OTHER
    }

    /**
     * The lane a search actually runs in. Without a cookie there is no
     * authenticated lane: a guest submit used to run the signed-in
     * plumbing minus the cookie, which never minted a visitor id and
     * adopted the first response's, poisoning later searches. Guests
     * always search as guests, so search works with no Gmail added.
     */
    fun effectiveAnonymous(requestedAnonymous: Boolean, hasCookie: Boolean): Boolean =
        requestedAnonymous || !hasCookie

    /**
     * Whether a cookie header can actually sign a request. A jar with no
     * SAPISID (empty, partial, or a stale non-auth remnant) is not a
     * session: treating mere presence as signed-in sent search down the
     * authenticated lane unsigned, where it was refused, and the guest
     * lane that would have answered was never reached first.
     */
    fun hasUsableCookie(cookie: String?): Boolean {
        if (cookie.isNullOrBlank()) return false
        return cookie.split(';').any { entry ->
            val name = entry.substringBefore('=').trim()
            val value = entry.substringAfter('=', "").trim()
            value.isNotEmpty() && name in SAPISID_NAMES
        }
    }

    private val SAPISID_NAMES = setOf("SAPISID", "__Secure-3PAPISID", "__Secure-1PAPISID")

    /**
     * Whether a response's visitor id may be stored. Never from a
     * refusal — that id was just burned — and never on the anonymous
     * lane at all, where the id's bound cookies are dropped by this
     * stack and presenting it alone earns empty/bot answers.
     */
    fun shouldAdoptResponseVisitor(anonymous: Boolean, refused: Boolean): Boolean =
        !anonymous && !refused

    /** Status label for failure logs: the HTTP status, or why there is none. */
    fun statusLabel(message: String?, refused: Boolean = false): String =
        httpStatus(message)?.toString() ?: if (refused) "refused" else "unknown"
}

/**
 * The shared retry budget of one user-initiated search.
 *
 * The layers that can repeat a search — refusal rotate in the client,
 * empty-page rotate and authenticated fallback in the repository, session
 * scope refresh around both — each used to spend their own retry, so one
 * tap could multiply into eight POSTs at 30s apiece and the skeleton sat
 * for minutes. They now draw from one purse: at most [maxPosts] search
 * POSTs and at most one visitor rotation per user search, whichever layer
 * asks first. Background shelf and catalogue searches pass no budget and
 * keep their old behaviour; only a search the user is watching is capped.
 */
class SearchRetryBudget(private val maxPosts: Int = MAX_USER_SEARCH_POSTS) {
    private var posts = 0
    private var rotated = false

    /** Spends one search POST; false when the purse is empty. */
    @Synchronized
    fun tryConsumePost(): Boolean {
        if (posts >= maxPosts) return false
        posts++
        return true
    }

    /** Whether another POST could still be spent, without spending it. */
    @Synchronized
    fun hasPostLeft(): Boolean = posts < maxPosts

    /** Spends the one visitor rotation; false when it is already spent. */
    @Synchronized
    fun tryRotate(): Boolean {
        if (rotated) return false
        rotated = true
        return true
    }

    @Synchronized
    fun postsUsed(): Int = posts

    companion object {
        /**
         * Initial POST + one rotate retry + one fallback/refresh POST
         * + one empty-page retry + one ANDROID_MUSIC guest-alternate
         * POST, so the alternate lane is never starved by the earlier
         * layers. The 15s deadline
         * still caps the whole chain on screen.
         */
        const val MAX_USER_SEARCH_POSTS = 5

        /** Overall ceiling for one user search, retry chain included. */
        const val USER_SEARCH_DEADLINE_MS = 15_000L
    }
}

/**
 * The auth mode of the last search the user actually ran, so a filter-tab
 * switch re-runs that search in the same mode instead of defaulting to
 * anonymous. Typing a new, unsubmitted query records anonymous again: it
 * has not been submitted, so it must not reach the account history through
 * a tab switch either.
 */
class SearchAuthModeTracker(initialAnonymous: Boolean = true) {
    var anonymous: Boolean = initialAnonymous
        private set

    fun record(anonymous: Boolean) {
        this.anonymous = anonymous
    }

    /** The mode a filter-tab switch re-runs the current search in. */
    fun forFilterChange(): Boolean = anonymous
}
