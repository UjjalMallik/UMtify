/*
 * Ported in part from Orpheon (https://github.com/kota-zo/Orpheon),
 * base/app/src/main/java/com/music/spotui/extensions/ExtensionStore.kt, GPL-3.0.
 * Repository index.json packs plus automatic topic discovery on GitHub,
 * GitLab and Codeberg; ratings/voting are still P1.
 */
package com.music.bitchord.extensions

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.util.concurrent.atomic.AtomicBoolean

/** One repository as the store shows it: its index, or why it could not be read. */
data class RepositoryState(
    val url: String,
    val catalog: Catalog? = null,
    val error: String? = null,
    val loading: Boolean = false,
) {
    val isOfficial: Boolean get() = url == ExtensionStore.OFFICIAL_REPO
    val name: String get() = catalog?.name ?: if (isOfficial) "Official" else url
}

object ExtensionStore {
    /**
     * Orpheon's official repository, verified in its source
     * (`ExtensionStore.kt:38` at 773dcc7): always read, non-removable, and
     * shown only once it lists at least one extension.
     */
    const val OFFICIAL_REPO = "https://raw.githubusercontent.com/kota-zo/myspoti-extensions/main/index.json"

    private val _repositories = MutableStateFlow<List<RepositoryState>>(emptyList())
    val repositories: StateFlow<List<RepositoryState>> = _repositories.asStateFlow()

    private val _refreshing = MutableStateFlow(false)
    val refreshing: StateFlow<Boolean> = _refreshing.asStateFlow()

    /** One refresh at a time, across every entry point (entry, manual, add/remove repo). */
    private val refreshGate = AtomicBoolean(false)

    fun sources(userUrls: List<String>): List<String> = (listOf(OFFICIAL_REPO) + userUrls).distinct()

    /** The official repository stays hidden until it actually lists something. */
    fun visible(state: RepositoryState): Boolean =
        !state.isOfficial || (state.catalog?.extensions?.isNotEmpty() == true)

    /** Discovered community extensions, with per-host warnings (rate limits keep cached entries). */
    data class CommunityState(
        val entries: List<Catalog.Entry> = emptyList(),
        val warnings: List<String> = emptyList(),
        val loading: Boolean = false,
        val loaded: Boolean = false,
        /** When discovery last completed with entries (or a clean empty result); 0 = never. */
        val updatedAtMs: Long = 0,
    )

    private val _community = MutableStateFlow(CommunityState())
    val community: StateFlow<CommunityState> = _community.asStateFlow()

    /** The persisted discovery result, so re-entry renders entries before any network. */
    @Serializable
    internal data class DiscoverySnapshot(
        val entries: List<Catalog.Entry> = emptyList(),
        val warnings: List<String> = emptyList(),
        val savedAtMs: Long = 0,
    )

    private const val SNAPSHOT_NAME = "discovery-snapshot.json"

    internal fun encodeSnapshot(snapshot: DiscoverySnapshot): String =
        ExtJson.encodeToString(DiscoverySnapshot.serializer(), snapshot)

    internal fun decodeSnapshot(text: String?): DiscoverySnapshot? =
        text?.let { runCatching { ExtJson.decodeFromString(DiscoverySnapshot.serializer(), it) }.getOrNull() }

    /**
     * A discovery result with entries younger than the 6-hour cache is not
     * re-run on entry; manual refresh ([force]) always re-runs. An empty
     * result never counts as fresh, so a failed first visit retries on the
     * next entry (the persisted 403/429 backoff still guards those hosts).
     */
    internal fun discoveryFresh(force: Boolean, entryCount: Int, updatedAtMs: Long, nowMs: Long): Boolean =
        !force && entryCount > 0 && updatedAtMs > 0 && nowMs - updatedAtMs in 0 until Discovery.CACHE_MS

    /**
     * Discovery never runs unsolicited: only an explicit Browse Community /
     * Check for updates ([includeDiscovery]) may start it. Entry renders the
     * curated catalog plus the persisted snapshot ([loadCached]) and waits
     * for the tap, however stale that snapshot is.
     */
    internal fun shouldDiscover(includeDiscovery: Boolean): Boolean = includeDiscovery

    /** Which code host a discovered entry came from, by its repository slug. */
    internal fun hostOf(entry: Catalog.Entry): CodeHost? {
        val repo = entry.repo ?: return null
        return when {
            repo.startsWith(CodeHost.GITLAB.key + ":") -> CodeHost.GITLAB
            repo.startsWith(CodeHost.CODEBERG.key + ":") -> CodeHost.CODEBERG
            else -> CodeHost.GITHUB
        }
    }

    /**
     * Per-host stale-keep merge: fresh entries win by id; a host whose
     * search failed (or answered from a stale cache) keeps its previous
     * entries instead of vanishing because another host succeeded.
     */
    internal fun mergeHostEntries(
        previous: List<Catalog.Entry>,
        freshByHost: Map<CodeHost, List<Catalog.Entry>>,
        failedHosts: Set<CodeHost>,
    ): List<Catalog.Entry> {
        val fresh = CodeHost.entries.flatMap { freshByHost[it].orEmpty() }
        val kept = previous.filter { hostOf(it) in failedHosts }
        return (fresh + kept)
            .filterNot { CuratedCatalog.isDeniedCommunity(it.name) }
            .filter { it.isAudioExtension() }
            .distinctBy { it.id }
    }

    /**
     * Entry load: publish the persisted discovery snapshot and placeholder
     * repository rows (so a user repository can still be removed) with
     * zero network. Index fetches happen only in [refresh], which callers
     * invoke from explicit controls (Check for updates / Browse Community /
     * add-repository), never from screen entry.
     */
    suspend fun loadCached() {
        withContext(Dispatchers.IO) {
            loadSnapshotIfNeeded()
            // Never clobber an explicit refresh that raced ahead of entry.
            val current = _repositories.value
            if (current.none { it.loading || it.catalog != null }) {
                val urls = sources(ExtensionManager.repositories.value)
                val previous = current.associateBy { it.url }
                _repositories.value = urls.map { url -> previous[url] ?: RepositoryState(url) }
            }
        }
    }

    /** Drops one repository row locally; removing a repository needs no network. */
    fun forgetRepository(url: String) {
        _repositories.value = _repositories.value.filterNot { it.url == url }
    }

    /** Publishes the persisted snapshot once, before any network work. IO thread only. */
    private fun loadSnapshotIfNeeded() {
        if (_community.value.loaded || _community.value.loading) return
        val snapshot = decodeSnapshot(ExtensionManager.readStoreCache(SNAPSHOT_NAME)) ?: return
        _community.value = CommunityState(
            // A snapshot persisted before a removal must not resurrect
            // denylisted extensions on entry.
            entries = snapshot.entries.filterNot {
                CuratedCatalog.isDeniedCommunity(it.name)
            }.filter { it.isAudioExtension() },
            warnings = snapshot.warnings,
            loading = false,
            loaded = true,
            updatedAtMs = snapshot.savedAtMs,
        )
    }

    /**
     * Explicit refresh only (Check for updates / Browse Community /
     * add-repository): reads every repository index and, when
     * [includeDiscovery], runs topic discovery in parallel; one source
     * failing leaves the others standing. [force] bypasses the 6-hour
     * discovery cache, still keeping stale entries on a 403/429. Screen
     * entry must call [loadCached] instead, never this.
     *
     * All of it — cache-file reads, the blocking OkHttp calls inside
     * [ExtensionManager.cachedText], JSON parsing — runs on
     * [Dispatchers.IO], never on the caller's thread: the screen calls this
     * from `LaunchedEffect`/Main and must stay jank-free. The work is
     * [NonCancellable] so leaving the screen mid-refresh still completes
     * and persists the snapshot for the next entry; every network call is
     * bounded by its call timeout, so this cannot hang indefinitely.
     */
    suspend fun refresh(force: Boolean = false, includeDiscovery: Boolean = false) {
        if (!refreshGate.compareAndSet(false, true)) return
        _refreshing.value = true
        try {
            withContext(Dispatchers.IO + NonCancellable) {
                loadSnapshotIfNeeded()
                val urls = sources(ExtensionManager.repositories.value)
                val previous = _repositories.value.associateBy { it.url }
                _repositories.value = urls.map { url ->
                    (previous[url] ?: RepositoryState(url)).copy(loading = true, error = null)
                }
                val results = coroutineScope {
                    urls.map { url ->
                        async(Dispatchers.IO) {
                            ExtensionManager.fetchCatalog(url).fold(
                                onSuccess = { RepositoryState(url, catalog = it) },
                                onFailure = { e ->
                                    if (e is CancellationException) throw e
                                    // Keep the last good catalog on error, like Orpheon.
                                    RepositoryState(
                                        url,
                                        catalog = previous[url]?.catalog,
                                        error = e.message ?: "Could not read this repository",
                                    )
                                },
                            )
                        }
                    }.awaitAll()
                }
                _repositories.value = results
                if (shouldDiscover(includeDiscovery)) {
                    discover(force)
                }
            }
        } finally {
            _refreshing.value = false
            refreshGate.set(false)
        }
    }

    /**
     * Every catalog that loaded, as (indexUrl, catalog) pairs for
     * [Store.newest]/[Store.updates]. Indexes come first and discovery last,
     * so an index entry (sha256-checked) wins a version tie.
     */
    fun catalogs(): List<Pair<String, Catalog>> =
        _repositories.value.mapNotNull { state -> state.catalog?.let { state.url to it.audioOnly() } } +
            listOf(
                Discovery.SOURCE to Catalog(
                    name = "Community",
                    extensions = _community.value.entries.filter { it.isAudioExtension() },
                ),
            )

    private const val MAX_SEARCH = 2 * 1024 * 1024
    private const val MAX_MANIFEST = 256 * 1024

    /**
     * Topic discovery: one search per host in parallel (6-hour disk cache),
     * then each repository's manifest (8 at a time, cached alike). A host
     * that fails or rate-limits keeps its cached entries and adds a warning;
     * it never wipes the other hosts. A repository whose manifest is
     * missing or refused is left out. Runs on [Dispatchers.IO] throughout,
     * so the searches and manifest fetches genuinely parallelize instead
     * of serializing on the Main thread.
     */
    private suspend fun discover(force: Boolean) {
        val previous = _community.value
        if (discoveryFresh(force, previous.entries.size, previous.updatedAtMs, System.currentTimeMillis())) {
            return
        }
        _community.value = previous.copy(loading = true)
        try {
            // One result per host, so a failed host can keep its own cached
            // entries instead of being wiped by another host's success.
            data class HostSearch(
                val host: CodeHost,
                val found: List<Discovery.Found>,
                val warning: String?,
                val failed: Boolean,
            )
            val searches = coroutineScope {
                CodeHost.entries.map { host ->
                    async(Dispatchers.IO) {
                        runCatching {
                            val cached = ExtensionManager.cachedText(
                                Discovery.searchUrl(host), Discovery.CACHE_MS, MAX_SEARCH, force,
                            )
                            HostSearch(
                                host = host,
                                found = cached.text?.let { Discovery.parse(host, it) }.orEmpty(),
                                warning = cached.staleReason?.let {
                                    "${host.label}: $it (showing cached)"
                                },
                                // A stale-cache answer is not a fresh success:
                                // it must not start a new 6-hour window.
                                failed = cached.staleReason != null,
                            )
                        }.getOrElse { e ->
                            if (e is CancellationException) throw e
                            HostSearch(
                                host = host,
                                found = emptyList(),
                                warning = "${host.label}: ${e.message ?: "search failed"}",
                                failed = true,
                            )
                        }
                    }
                }.awaitAll()
            }
            val warnings = searches.mapNotNull { it.warning }
            val failedHosts = searches.filter { it.failed }.map { it.host }.toSet()
            val gate = Semaphore(8)
            val freshByHost = coroutineScope {
                searches.map { search ->
                    async(Dispatchers.IO) {
                        val entries = search.found.map { repo ->
                            async(Dispatchers.IO) {
                                gate.withPermit {
                                    runCatching {
                                        val url = repo.manifestUrl() ?: return@runCatching null
                                        val text = ExtensionManager.cachedText(
                                            url, Discovery.CACHE_MS, MAX_MANIFEST, force,
                                        ).text ?: return@runCatching null
                                        Manifest.parse(text)
                                            .takeIf { it.problems().isEmpty() && it.isLoginFreeAudioExtension() }
                                            ?.let { Discovery.entry(repo, it) }
                                    }.getOrElse { e ->
                                        if (e is CancellationException) throw e
                                        null
                                    }
                                }
                            }
                        }.awaitAll().filterNotNull()
                        search.host to entries
                    }
                }.awaitAll().toMap()
            }
            val merged = mergeHostEntries(previous.entries, freshByHost, failedHosts)
                .ifEmpty { if (warnings.isNotEmpty()) previous.entries else emptyList() }
            // Only a complete run (every host answered fresh, even with a
            // clean empty result) starts a fresh 6-hour window. A partial
            // run keeps the old timestamp: its merged list still contains
            // stale entries and must not pose as fully updated.
            val complete = failedHosts.isEmpty()
            val state = CommunityState(
                entries = merged,
                warnings = warnings,
                loading = false,
                loaded = true,
                updatedAtMs = if (complete) System.currentTimeMillis() else previous.updatedAtMs,
            )
            _community.value = state
            if (merged.isNotEmpty() || warnings.isEmpty()) {
                ExtensionManager.writeStoreCache(
                    SNAPSHOT_NAME,
                    encodeSnapshot(DiscoverySnapshot(state.entries, state.warnings, state.updatedAtMs)),
                )
            }
        } catch (e: CancellationException) {
            _community.value = previous.copy(loading = false)
            throw e
        }
    }
}
