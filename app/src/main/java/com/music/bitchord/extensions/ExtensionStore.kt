/*
 * Ported in part from Orpheon (https://github.com/kota-zo/Orpheon),
 * base/app/src/main/java/com/music/spotui/extensions/ExtensionStore.kt, GPL-3.0.
 * Repository index.json packs plus automatic topic discovery on GitHub,
 * GitLab and Codeberg; ratings/voting are still P1.
 */
package com.music.bitchord.extensions

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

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
    )

    private val _community = MutableStateFlow(CommunityState())
    val community: StateFlow<CommunityState> = _community.asStateFlow()

    /**
     * Reads every repository index and runs topic discovery in parallel;
     * one source failing leaves the others standing. [force] (manual
     * refresh) bypasses the 6-hour discovery cache, still keeping stale
     * entries on a 403/429.
     */
    suspend fun refresh(force: Boolean = false) {
        if (_refreshing.value) return
        _refreshing.value = true
        val urls = sources(ExtensionManager.repositories.value)
        val previous = _repositories.value.associateBy { it.url }
        _repositories.value = urls.map { url ->
            (previous[url] ?: RepositoryState(url)).copy(loading = true, error = null)
        }
        try {
            val results = coroutineScope {
                urls.map { url ->
                    async {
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
            discover(force)
        } finally {
            _refreshing.value = false
        }
    }

    /**
     * Every catalog that loaded, as (indexUrl, catalog) pairs for
     * [Store.newest]/[Store.updates]. Indexes come first and discovery last,
     * so an index entry (sha256-checked) wins a version tie.
     */
    fun catalogs(): List<Pair<String, Catalog>> =
        _repositories.value.mapNotNull { state -> state.catalog?.let { state.url to it } } +
            listOf(Discovery.SOURCE to Catalog(name = "Community", extensions = _community.value.entries))

    private const val MAX_SEARCH = 2 * 1024 * 1024
    private const val MAX_MANIFEST = 256 * 1024

    /**
     * Topic discovery: one search per host in parallel (6-hour disk cache),
     * then each repository's manifest (8 at a time, cached alike). A host
     * that fails or rate-limits keeps its cached entries and adds a warning;
     * it never wipes the other hosts. A repository whose manifest is
     * missing or refused is left out.
     */
    private suspend fun discover(force: Boolean) {
        val previous = _community.value
        _community.value = previous.copy(loading = true)
        val warnings = mutableListOf<String>()
        try {
            val found = coroutineScope {
                CodeHost.entries.map { host ->
                    async {
                        runCatching {
                            val cached = ExtensionManager.cachedText(
                                Discovery.searchUrl(host), Discovery.CACHE_MS, MAX_SEARCH, force,
                            )
                            cached.staleReason?.let {
                                synchronized(warnings) { warnings += "${host.label}: $it (showing cached)" }
                            }
                            cached.text?.let { Discovery.parse(host, it) }.orEmpty()
                        }.getOrElse { e ->
                            if (e is CancellationException) throw e
                            synchronized(warnings) {
                                warnings += "${host.label}: ${e.message ?: "search failed"}"
                            }
                            emptyList()
                        }
                    }
                }.awaitAll().flatten()
            }
            val gate = Semaphore(8)
            val entries = coroutineScope {
                found.map { repo ->
                    async {
                        gate.withPermit {
                            runCatching {
                                val url = repo.manifestUrl() ?: return@runCatching null
                                val text = ExtensionManager.cachedText(
                                    url, Discovery.CACHE_MS, MAX_MANIFEST, force,
                                ).text ?: return@runCatching null
                                Manifest.parse(text)
                                    .takeIf { it.problems().isEmpty() }
                                    ?.let { Discovery.entry(repo, it) }
                            }.getOrElse { e ->
                                if (e is CancellationException) throw e
                                null
                            }
                        }
                    }
                }.awaitAll().filterNotNull()
            }
            _community.value = CommunityState(
                entries = entries.distinctBy { it.id }
                    .ifEmpty { if (warnings.isNotEmpty()) previous.entries else emptyList() },
                warnings = warnings.toList(),
                loading = false,
                loaded = true,
            )
        } catch (e: CancellationException) {
            _community.value = previous.copy(loading = false)
            throw e
        }
    }
}
