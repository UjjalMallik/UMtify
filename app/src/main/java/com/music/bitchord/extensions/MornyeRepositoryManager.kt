package com.music.bitchord.extensions

import android.content.Context
import android.content.SharedPreferences
import com.music.bitchord.auth.EncryptedPrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Manages built-in (`mornyeapp/Mornye-Extension`) and user-added Mornye repositories,
 * fetching/caching their `registry.json` catalogs and downloading `.sflx` packages
 * with SHA-256 verification.
 */
object MornyeRepositoryManager {

    const val OFFICIAL_REPO_ID = "mornye_official"
    const val OFFICIAL_REPO_URL = "https://raw.githubusercontent.com/mornyeapp/Mornye-Extension/main/registry.json"
    private const val PREFS_NAME = "mornye_repositories_enc"
    private const val PREFS_PLAIN = "mornye_repositories_plain"
    private const val KEY_REPOS = "repositories_v1"

    private lateinit var prefs: SharedPreferences

    private val httpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    private val _repositories = MutableStateFlow<List<MornyeRepositoryRecord>>(emptyList())
    val repositories: StateFlow<List<MornyeRepositoryRecord>> = _repositories.asStateFlow()

    fun init(context: Context) {
        if (::prefs.isInitialized) return
        prefs = EncryptedPrefs.open(context.applicationContext, PREFS_NAME, PREFS_PLAIN)
        val stored = prefs.getString(KEY_REPOS, null)?.let { raw ->
            runCatching {
                MornyeJson.decodeFromString(ListSerializer(MornyeRepositoryRecord.serializer()), raw)
            }.getOrNull()
        }.orEmpty()
        val withOfficial = if (stored.any { it.builtIn || it.url == OFFICIAL_REPO_URL }) {
            stored.map {
                if (it.url == OFFICIAL_REPO_URL) it.copy(id = OFFICIAL_REPO_ID, builtIn = true, name = it.name.ifBlank { "Mornye" })
                else it
            }
        } else {
            listOf(
                MornyeRepositoryRecord(
                    id = OFFICIAL_REPO_ID,
                    url = OFFICIAL_REPO_URL,
                    name = "Mornye",
                    builtIn = true,
                ),
            ) + stored
        }
        persist(withOfficial)
    }

    private fun persist(list: List<MornyeRepositoryRecord>) {
        _repositories.value = list
        if (::prefs.isInitialized) {
            prefs.edit()
                .putString(KEY_REPOS, MornyeJson.encodeToString(ListSerializer(MornyeRepositoryRecord.serializer()), list))
                .apply()
        }
    }

    suspend fun refreshAll(): Result<List<MornyeRepositoryRecord>> = withContext(Dispatchers.IO) {
        val current = _repositories.value
        val updated = coroutineScope {
            current.map { repo ->
                async { fetchRepo(repo) }
            }.awaitAll()
        }
        persist(updated)
        val firstErr = updated.firstOrNull { it.lastError != null && it.entries.isEmpty() }?.lastError
        if (firstErr != null && updated.all { it.entries.isEmpty() }) {
            Result.failure(IllegalStateException(firstErr))
        } else {
            Result.success(updated)
        }
    }

    suspend fun addRepository(rawUrl: String): Result<MornyeRepositoryRecord> = withContext(Dispatchers.IO) {
        runCatching {
            val url = rawUrl.trim()
            require(url.startsWith("https://", ignoreCase = true) || url.startsWith("http://", ignoreCase = true)) {
                "Enter an https:// or http:// repository registry.json URL"
            }
            if (_repositories.value.any { it.url.equals(url, ignoreCase = true) }) {
                throw IllegalArgumentException("This repository is already added")
            }
            val id = "repo_" + MornyePackageParser.sha256Hex(url.toByteArray()).take(10)
            val draft = MornyeRepositoryRecord(id = id, url = url, name = deriveRepoName(url), builtIn = false)
            val fetched = fetchRepo(draft)
            if (fetched.lastError != null && fetched.entries.isEmpty()) {
                throw IllegalStateException(fetched.lastError)
            }
            persist(_repositories.value + fetched)
            fetched
        }
    }

    fun removeRepository(id: String) {
        val target = _repositories.value.firstOrNull { it.id == id } ?: return
        if (target.builtIn) return
        persist(_repositories.value.filterNot { it.id == id })
    }

    fun findEntry(repositoryId: String, extensionId: String): MornyeRegistryEntry? =
        _repositories.value.firstOrNull { it.id == repositoryId }
            ?.entries?.firstOrNull { it.id == extensionId || it.name == extensionId }

    fun allCatalogEntries(): List<Pair<MornyeRepositoryRecord, MornyeRegistryEntry>> =
        _repositories.value.flatMap { repo -> repo.entries.map { entry -> repo to entry } }

    suspend fun downloadPackage(url: String, expectedSha256: String? = null): Result<ByteArray> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanUrl = url.trim()
            require(cleanUrl.startsWith("https://", ignoreCase = true) || cleanUrl.startsWith("http://", ignoreCase = true)) {
                "Unsupported package URL"
            }
            val req = Request.Builder()
                .url(cleanUrl)
                .header("User-Agent", "UMtify/1.0 Mornye-compatible/5.3.0")
                .build()
            val bytes = httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IllegalStateException("Download failed: HTTP ${resp.code}")
                }
                val body = resp.body ?: throw IllegalStateException("Empty package body")
                val out = ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                body.byteStream().use { stream ->
                    while (true) {
                        val n = stream.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        if (out.size() > MornyePackageParser.MAX_PACKAGE_BYTES) {
                            throw IllegalStateException("Package exceeds 32 MB")
                        }
                    }
                }
                out.toByteArray()
            }
            val expected = expectedSha256?.trim()?.lowercase(Locale.ROOT).orEmpty()
            if (expected.isNotEmpty()) {
                val actual = MornyePackageParser.sha256Hex(bytes)
                if (actual != expected) {
                    throw IllegalStateException("SHA-256 verification failed for package")
                }
            }
            bytes
        }
    }

    private fun fetchRepo(repo: MornyeRepositoryRecord): MornyeRepositoryRecord {
        return runCatching {
            val req = Request.Builder()
                .url(repo.url)
                .header("User-Agent", "UMtify/1.0 Mornye-compatible/5.3.0")
                .build()
            val body = httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
                resp.body?.string() ?: throw IllegalStateException("Empty response")
            }
            val payload = MornyeJson.decodeFromString(MornyeRegistryPayload.serializer(), body)
            val resolvedName = payload.name?.takeIf { it.isNotBlank() }
                ?: if (repo.builtIn) "Mornye" else repo.name.ifBlank { deriveRepoName(repo.url) }
            repo.copy(
                name = resolvedName,
                refreshedAtMs = System.currentTimeMillis(),
                lastError = null,
                entries = payload.extensions,
            )
        }.getOrElse { err ->
            repo.copy(lastError = err.message ?: "Could not fetch repository")
        }
    }

    private fun deriveRepoName(url: String): String {
        val host = runCatching { java.net.URI(url).host }.getOrNull().orEmpty()
        return host.ifBlank { "Custom repository" }
    }
}
