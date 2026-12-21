/*
 * Ported in part from Orpheon (https://github.com/kota-zo/Orpheon),
 * base/app/src/main/java/com/music/spotui/extensions/ExtensionStore.kt, GPL-3.0.
 * Minimal P0 form: repository index.json packs only, no topic discovery,
 * ratings or voting (those are P1).
 */
package com.music.bitchord.extensions

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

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

    /** Reads every repository index in parallel; one failing leaves the others standing. */
    suspend fun refresh() {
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
        } finally {
            _refreshing.value = false
        }
    }

    /** Every catalog that loaded, as (indexUrl, catalog) pairs for [Store.newest]/[Store.updates]. */
    fun catalogs(): List<Pair<String, Catalog>> =
        _repositories.value.mapNotNull { state -> state.catalog?.let { state.url to it } }
}
