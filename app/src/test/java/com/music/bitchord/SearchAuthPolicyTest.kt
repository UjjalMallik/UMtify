package com.music.bitchord

import com.music.bitchord.data.SearchAuthModeTracker
import com.music.bitchord.data.SearchAuthPolicy
import com.music.bitchord.data.SearchRetryBudget
import com.music.bitchord.data.model.SearchFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The filter-tab auth downgrade: an authenticated submit followed by an
 * Albums/Playlists tab used to re-run anonymously, get refused with HTTP
 * 401/403, waste a scope-refresh retry on the identical anonymous request,
 * and then tell a signed-in listener to sign in again.
 */
class SearchAuthPolicyTest {

    // ---- Auth preservation across filter tabs ----------------------------

    @Test
    fun `filter tab preserves the mode the search was run in`() {
        val mode = SearchAuthModeTracker()
        // Nothing run yet: anonymous, so an unsubmitted query stays out of
        // the account history.
        assertTrue(mode.forFilterChange())

        // Explicit submit is authenticated; the Albums tab must stay so.
        mode.record(anonymous = false)
        assertFalse(mode.forFilterChange())
        assertFalse(mode.forFilterChange())

        // Picking a suggestion/history row is anonymous; tabs stay so.
        mode.record(anonymous = true)
        assertTrue(mode.forFilterChange())

        // Typing a new query records anonymous again (onQueryChange), so a
        // tab switch cannot carry an unsubmitted query into history.
        mode.record(anonymous = false)
        mode.record(anonymous = true)
        assertTrue(mode.forFilterChange())
    }

    @Test
    fun `authenticated fallback upgrades the preserved mode`() {
        val mode = SearchAuthModeTracker()
        mode.record(anonymous = true)
        // The anonymous page was refused and the fallback answered
        // authenticated; published() records the answering mode so the
        // next tab does not repeat the refusal.
        mode.record(anonymous = false)
        assertFalse(mode.forFilterChange())
    }

    // ---- Refusal classification ------------------------------------------

    @Test
    fun `http refusal status is read from ktor style messages`() {
        assertEquals(
            401,
            SearchAuthPolicy.httpStatus(
                "Client request(POST https://music.youtube.com/youtubei/v1/search) " +
                    "invalid: 401 Unauthorized. Text: \"\"",
            ),
        )
        assertEquals(403, SearchAuthPolicy.httpStatus("403 Forbidden"))
        assertNull(SearchAuthPolicy.httpStatus("Unable to resolve host"))
        assertNull(SearchAuthPolicy.httpStatus(null))
        // No false positives from longer numbers containing the digits.
        assertNull(SearchAuthPolicy.httpStatus("error 14013"))
        assertNull(SearchAuthPolicy.httpStatus("took 4030 ms"))
    }

    @Test
    fun `failure kind matrix`() {
        assertEquals(
            SearchAuthPolicy.FailureKind.UNAUTHORIZED,
            SearchAuthPolicy.failureKind("401 Unauthorized"),
        )
        assertEquals(
            SearchAuthPolicy.FailureKind.FORBIDDEN,
            SearchAuthPolicy.failureKind("403 Forbidden"),
        )
        assertEquals(
            SearchAuthPolicy.FailureKind.REFUSED,
            SearchAuthPolicy.failureKind("Search blocked by a bot check", refused = true),
        )
        assertEquals(
            SearchAuthPolicy.FailureKind.OTHER,
            SearchAuthPolicy.failureKind("Socket timeout"),
        )
        assertEquals("401", SearchAuthPolicy.statusLabel("401 Unauthorized"))
        assertEquals("refused", SearchAuthPolicy.statusLabel("blocked", refused = true))
        assertEquals("unknown", SearchAuthPolicy.statusLabel("Socket timeout"))
    }

    // ---- Authenticated fallback gate --------------------------------------

    @Test
    fun `only a refused anonymous user search with a cookie retries authenticated`() {
        for (kind in SearchAuthPolicy.FailureKind.entries) {
            val refused = kind != SearchAuthPolicy.FailureKind.OTHER
            assertEquals(
                "kind=$kind",
                refused,
                SearchAuthPolicy.shouldRetryAuthenticated(
                    anonymous = true,
                    userInitiated = true,
                    hasCookie = true,
                    kind = kind,
                ),
            )
            // Background shelves never upgrade themselves to authenticated.
            assertFalse(
                SearchAuthPolicy.shouldRetryAuthenticated(
                    anonymous = true,
                    userInitiated = false,
                    hasCookie = true,
                    kind = kind,
                ),
            )
            // Already authenticated: nothing to fall back to.
            assertFalse(
                SearchAuthPolicy.shouldRetryAuthenticated(
                    anonymous = false,
                    userInitiated = true,
                    hasCookie = true,
                    kind = kind,
                ),
            )
            // No session to retry under.
            assertFalse(
                SearchAuthPolicy.shouldRetryAuthenticated(
                    anonymous = true,
                    userInitiated = true,
                    hasCookie = false,
                    kind = kind,
                ),
            )
        }
    }

    // ---- Visitor rotation and scope refresh -------------------------------

    @Test
    fun `http refusal earns one visitor rotation and other failures do not`() {
        assertTrue(SearchAuthPolicy.shouldRotateVisitorOnHttpFailure("401 Unauthorized"))
        assertTrue(SearchAuthPolicy.shouldRotateVisitorOnHttpFailure("403 Forbidden"))
        assertFalse(SearchAuthPolicy.shouldRotateVisitorOnHttpFailure("500 Internal Server Error"))
        assertFalse(SearchAuthPolicy.shouldRotateVisitorOnHttpFailure("Socket timeout"))
        assertFalse(SearchAuthPolicy.shouldRotateVisitorOnHttpFailure(null))
    }

    @Test
    fun `transient failures earn the guest alternate lane for user searches`() {
        assertTrue(SearchAuthPolicy.isTransientHttpFailure("429 Too Many Requests"))
        assertTrue(SearchAuthPolicy.isTransientHttpFailure("500 Internal Server Error"))
        assertTrue(SearchAuthPolicy.isTransientHttpFailure("503 Service Unavailable"))
        assertFalse(SearchAuthPolicy.isTransientHttpFailure("401 Unauthorized"))
        assertFalse(SearchAuthPolicy.isTransientHttpFailure("Socket timeout"))
        // Every failure class earns the alternate for a user search
        // with budget left; background searches never spend it.
        assertTrue(
            SearchAuthPolicy.shouldTryGuestAlternateOnFailure(
                userInitiated = true, hasPostLeft = true,
            ),
        )
        assertFalse(
            SearchAuthPolicy.shouldTryGuestAlternateOnFailure(
                userInitiated = false, hasPostLeft = true,
            ),
        )
        assertFalse(
            SearchAuthPolicy.shouldTryGuestAlternateOnFailure(
                userInitiated = true, hasPostLeft = false,
            ),
        )
    }

    @Test
    fun `scope refresh retry is never futile anonymous repetition`() {
        // Anonymous search: refreshing the session scope changes nothing.
        assertFalse(
            SearchAuthPolicy.shouldRefreshScope(anonymous = true, rejected = true, hasCookie = true),
        )
        // Authenticated search and non-search calls keep the refresh.
        assertTrue(
            SearchAuthPolicy.shouldRefreshScope(anonymous = false, rejected = true, hasCookie = true),
        )
        assertTrue(
            SearchAuthPolicy.shouldRefreshScope(anonymous = null, rejected = true, hasCookie = true),
        )
        // Nothing to refresh without a cookie, nothing to retry if not rejected.
        assertFalse(
            SearchAuthPolicy.shouldRefreshScope(anonymous = false, rejected = true, hasCookie = false),
        )
        assertFalse(
            SearchAuthPolicy.shouldRefreshScope(anonymous = false, rejected = false, hasCookie = true),
        )
        assertTrue(SearchAuthPolicy.isRejected("401 Unauthorized"))
        assertTrue(SearchAuthPolicy.isRejected("Request rejected"))
        assertTrue(SearchAuthPolicy.isRejected("blocked", refused = true))
        assertFalse(SearchAuthPolicy.isRejected("Socket timeout"))
    }

    // ---- Honest error mapping ---------------------------------------------

    @Test
    fun `sign in again only for an authenticated 401 with a cookie`() {
        val unauthorized = SearchAuthPolicy.FailureKind.UNAUTHORIZED
        val forbidden = SearchAuthPolicy.FailureKind.FORBIDDEN
        val refused = SearchAuthPolicy.FailureKind.REFUSED
        val other = SearchAuthPolicy.FailureKind.OTHER
        val signIn = SearchAuthPolicy.ErrorKind.SIGN_IN_AGAIN
        val generic = SearchAuthPolicy.ErrorKind.GENERIC_REFUSAL

        assertEquals(signIn, SearchAuthPolicy.errorKind(anonymous = false, hasCookie = true, kind = unauthorized))
        // The reported bug: anonymous tab, signed in, told to sign in again.
        assertEquals(generic, SearchAuthPolicy.errorKind(anonymous = true, hasCookie = true, kind = unauthorized))
        assertEquals(generic, SearchAuthPolicy.errorKind(anonymous = true, hasCookie = false, kind = unauthorized))
        // Authenticated but no cookie in play: there is no sign-in to redo.
        assertEquals(generic, SearchAuthPolicy.errorKind(anonymous = false, hasCookie = false, kind = unauthorized))
        // 403 and in-body refusals say nothing about the sign-in.
        assertEquals(generic, SearchAuthPolicy.errorKind(anonymous = false, hasCookie = true, kind = forbidden))
        assertEquals(generic, SearchAuthPolicy.errorKind(anonymous = true, hasCookie = true, kind = forbidden))
        assertEquals(generic, SearchAuthPolicy.errorKind(anonymous = false, hasCookie = true, kind = refused))
        assertEquals(generic, SearchAuthPolicy.errorKind(anonymous = true, hasCookie = true, kind = refused))
        assertEquals(
            SearchAuthPolicy.ErrorKind.OTHER,
            SearchAuthPolicy.errorKind(anonymous = false, hasCookie = true, kind = other),
        )
        assertEquals(
            SearchAuthPolicy.ErrorKind.OTHER,
            SearchAuthPolicy.errorKind(anonymous = true, hasCookie = true, kind = other),
        )
    }

    // ---- Cache key auth mode ----------------------------------------------

    @Test
    fun `search cache key separates auth modes`() {
        val policy = com.music.bitchord.ui.SearchCachePolicy
        assertTrue(
            policy.key("arijit singh", SearchFilter.ALBUMS, "en", anonymous = true) !=
                policy.key("arijit singh", SearchFilter.ALBUMS, "en", anonymous = false),
        )
        // Normalization still applies within a mode.
        assertEquals(
            policy.key("  Arijit   Singh ", SearchFilter.ALBUMS, "en", anonymous = false),
            policy.key("arijit singh", SearchFilter.ALBUMS, "en", anonymous = false),
        )
        // The default stays the anonymous key existing callers meant.
        assertEquals(
            policy.key("arijit singh", SearchFilter.ALBUMS, "en"),
            policy.key("arijit singh", SearchFilter.ALBUMS, "en", anonymous = true),
        )
    }

    // ---- Retry budget / deadline ------------------------------------------

    @Test
    fun `refusal rotate plus fallbacks is five posts at most`() {
        val budget = SearchRetryBudget()
        assertTrue(budget.tryConsumePost()) // anonymous first POST
        assertTrue(budget.hasPostLeft() && budget.tryRotate())
        assertTrue(budget.tryConsumePost()) // rotated retry
        // Refused again: the ANDROID_MUSIC guest lane is the third POST.
        assertTrue(budget.hasPostLeft())
        assertTrue(budget.tryConsumePost())
        // And the authenticated fallback still has the fourth.
        assertTrue(budget.hasPostLeft())
        assertTrue(budget.tryConsumePost())
        // The fifth is reserved so the alternate lane is never starved
        // by scope-refresh/empty layers spending ahead of it.
        assertTrue(budget.hasPostLeft())
        assertTrue(budget.tryConsumePost())
        assertFalse(budget.hasPostLeft())
        assertFalse(budget.tryConsumePost())
        assertFalse(budget.tryRotate())
        assertEquals(5, budget.postsUsed())
    }

    @Test
    fun `empty rotate and refusal rotate share the one rotation`() {
        val budget = SearchRetryBudget()
        assertTrue(budget.tryConsumePost()) // first POST, empty page
        assertTrue(budget.hasPostLeft() && budget.tryRotate()) // empty rotate
        assertTrue(budget.tryConsumePost()) // second POST, refused in-body
        // The refusal layer may not rotate a second time in this search.
        assertFalse(budget.tryRotate())
        // But the authenticated fallback still has its one POST.
        assertTrue(budget.hasPostLeft())
    }

    @Test
    fun `scope refresh repeat is refused once the budget is spent`() {
        val budget = SearchRetryBudget()
        assertTrue(budget.tryConsumePost()) // authenticated POST
        assertTrue(budget.tryRotate())
        assertTrue(budget.tryConsumePost()) // refusal retry
        assertTrue(budget.hasPostLeft()) // scope refresh may repeat once
        assertTrue(budget.tryConsumePost())
        // The empty-page retry and the guest alternate lane each keep
        // their reserved POST, then the purse is spent.
        assertTrue(budget.hasPostLeft())
        assertTrue(budget.tryConsumePost())
        assertTrue(budget.hasPostLeft())
        assertTrue(budget.tryConsumePost())
        assertFalse(budget.hasPostLeft())
        assertFalse(budget.tryConsumePost())
    }

    @Test
    fun `user search deadline is fifteen seconds`() {
        assertEquals(15_000L, SearchRetryBudget.USER_SEARCH_DEADLINE_MS)
        assertEquals(5, SearchRetryBudget.MAX_USER_SEARCH_POSTS)
    }

    // ---- Guest lane: no Gmail required, no poisoned second search -----

    @Test
    fun `guest submit always takes the guest lane`() {
        // No cookie: even an "authenticated" submit is a guest search.
        assertTrue(SearchAuthPolicy.effectiveAnonymous(requestedAnonymous = false, hasCookie = false))
        assertTrue(SearchAuthPolicy.effectiveAnonymous(requestedAnonymous = true, hasCookie = false))
        // Signed in: the requested mode stands (submit records history,
        // suggestion picks stay anonymous).
        assertFalse(SearchAuthPolicy.effectiveAnonymous(requestedAnonymous = false, hasCookie = true))
        assertTrue(SearchAuthPolicy.effectiveAnonymous(requestedAnonymous = true, hasCookie = true))
    }

    // There is no response-visitor adoption policy to test: adoption
    // in any lane was the poison (first search adopted the response
    // id, its bound cookies were dropped, later searches presented it
    // alone), so the policy function itself was removed rather than
    // left as a trap that said authenticated adoption was fine.

    @Test
    fun `authenticated empty page is refusal class not believed`() {
        // Signed-in 200-with-zero-rows: rotate in the issuing lane,
        // then cross-check the guest alternate lane. Only an
        // independent lane answering empty is genuine no-results.
        assertEquals(
            SearchAuthPolicy.EmptyPageAction.ROTATE_AND_RETRY,
            SearchAuthPolicy.emptyPageAction(
                userInitiated = true, hasPostLeft = true, rotationAvailable = true,
            ),
        )
        // Refusal already spent the rotation and the rotated page
        // came back empty: straight to the alternate lane.
        assertEquals(
            SearchAuthPolicy.EmptyPageAction.TRY_GUEST_ALTERNATE,
            SearchAuthPolicy.emptyPageAction(
                userInitiated = true, hasPostLeft = true, rotationAvailable = false,
            ),
        )
        // Budget spent: nothing left to ask, empty stands.
        assertEquals(
            SearchAuthPolicy.EmptyPageAction.BELIEVE_EMPTY,
            SearchAuthPolicy.emptyPageAction(
                userInitiated = true, hasPostLeft = false, rotationAvailable = false,
            ),
        )
        // Background searches never spend the alternate lane.
        assertEquals(
            SearchAuthPolicy.EmptyPageAction.BELIEVE_EMPTY,
            SearchAuthPolicy.emptyPageAction(
                userInitiated = false, hasPostLeft = true, rotationAvailable = false,
            ),
        )
    }

    @Test
    fun `dead auth lane is distrusted for a bounded window only`() {
        val ttl = SearchAuthPolicy.AUTH_LANE_DISTRUST_TTL_NANOS
        // Never armed.
        assertFalse(SearchAuthPolicy.authLaneDistrusted(0L, nowNanos = 123L))
        // Fresh: guest lane first, no 60s auth repeat per search.
        assertTrue(SearchAuthPolicy.authLaneDistrusted(1_000L, nowNanos = 1_000L + ttl - 1))
        // Window over: the session is retried authenticated again.
        assertFalse(SearchAuthPolicy.authLaneDistrusted(1_000L, nowNanos = 1_000L + ttl))
    }

    @Test
    fun `continuation token never crosses lanes`() {
        assertTrue(SearchAuthPolicy.mayCrossContinuationLane(issuedAnonymous = true, retryAnonymous = true))
        assertTrue(SearchAuthPolicy.mayCrossContinuationLane(issuedAnonymous = false, retryAnonymous = false))
        // Guest token resubmitted authenticated, and the reverse.
        assertFalse(SearchAuthPolicy.mayCrossContinuationLane(issuedAnonymous = true, retryAnonymous = false))
        assertFalse(SearchAuthPolicy.mayCrossContinuationLane(issuedAnonymous = false, retryAnonymous = true))
    }

    @Test
    fun `three guest searches in a row each get a fresh budget`() {
        // First, second and third search: the budget is per search, so
        // a refused first search cannot starve the ones after it, and
        // every filter tab gets the same full purse.
        for (filter in SearchFilter.entries) {
            repeat(3) {
                val budget = SearchRetryBudget()
                assertTrue("filter=$filter", budget.tryConsumePost()) // WEB_REMIX guest
                assertTrue(budget.tryRotate())
                assertTrue(budget.tryConsumePost()) // rotated retry
                assertTrue(budget.tryConsumePost()) // ANDROID_MUSIC lane
                assertTrue(budget.hasPostLeft())
            }
        }
    }

    @Test
    fun `empty or partial cookie is not a usable session`() {
        assertFalse(SearchAuthPolicy.hasUsableCookie(null))
        assertFalse(SearchAuthPolicy.hasUsableCookie(""))
        assertFalse(SearchAuthPolicy.hasUsableCookie("  "))
        assertFalse(SearchAuthPolicy.hasUsableCookie("VISITOR_INFO1_LIVE=abc; PREF=tz=UTC"))
        assertFalse(SearchAuthPolicy.hasUsableCookie("SAPISID="))
        assertFalse(SearchAuthPolicy.hasUsableCookie("XAPISID=abc"))
        assertTrue(SearchAuthPolicy.hasUsableCookie("SAPISID=abc; HSID=def"))
        assertTrue(SearchAuthPolicy.hasUsableCookie("__Secure-3PAPISID=abc"))
        assertTrue(SearchAuthPolicy.hasUsableCookie("__Secure-1PAPISID=abc"))
        // An unusable jar takes the guest lane, like no cookie at all.
        assertTrue(
            SearchAuthPolicy.effectiveAnonymous(
                requestedAnonymous = false,
                hasCookie = SearchAuthPolicy.hasUsableCookie("PREF=tz=UTC"),
            ),
        )
    }

    @Test
    fun `empty guest page still leaves a post for the alternate lane`() {
        val budget = SearchRetryBudget()
        assertTrue(budget.tryConsumePost()) // first page, empty
        assertTrue(budget.hasPostLeft() && budget.tryRotate())
        assertTrue(budget.tryConsumePost()) // rotated page, still empty
        // The alternate guest lane decides before "no results" is believed.
        assertTrue(budget.hasPostLeft())
        assertTrue(budget.tryConsumePost())
    }
}
