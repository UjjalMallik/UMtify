/*
 * Ported from Orpheon (https://github.com/kota-zo/Orpheon),
 * base/extensions/src/main/kotlin/app/myspoti/extensions/Discovery.kt, GPL-3.0.
 * Ratings/voting (GitHubAuth/Ranking) are not ported yet (P1).
 */
package com.music.bitchord.extensions

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * The store's discovery on GitHub, GitLab and Codeberg: every public repository with the topic
 * [TOPIC] is offered, along with the repositories' indexes. One search call per host and store
 * visit, cached 6 hours (GitHub's API allows 10 searches a minute without an account); the
 * manifests and packages then come from the hosts' file addresses, which have no such limit.
 * Ratings/voting are not ported yet (P1).
 */
object Discovery {
    const val TOPIC = "myspoti-extension"

    /** The pseudo-address the discovered extensions are listed under in the store. */
    const val SOURCE = "github:topic/$TOPIC"

    const val CACHE_MS = 6 * 3600 * 1000L

    /** Up to 100 repositories with the topic, the most recently pushed first. */
    const val SEARCH_URL = "https://api.github.com/search/repositories?q=topic:$TOPIC+fork:true+archived:false&sort=updated&order=desc&per_page=100"

    /** Up to 100 public GitLab projects with the topic, the most recently active first. */
    const val GITLAB_SEARCH_URL = "https://gitlab.com/api/v4/projects?topic=$TOPIC&visibility=public&archived=false&order_by=last_activity_at&sort=desc&per_page=100"

    /** Up to 50 Codeberg repositories with the topic (`topic=true`: the query is matched against topics), the most recently updated first. */
    const val CODEBERG_SEARCH_URL = "https://codeberg.org/api/v1/repos/search?q=$TOPIC&topic=true&archived=false&sort=updated&order=desc&limit=50"

    /** The search address of [host]. */
    fun searchUrl(host: CodeHost) = when (host) {
        CodeHost.GITHUB -> SEARCH_URL
        CodeHost.GITLAB -> GITLAB_SEARCH_URL
        CodeHost.CODEBERG -> CODEBERG_SEARCH_URL
    }

    @Serializable
    data class Owner(val login: String = "", val id: Long = 0)

    /** A repository as the search answers it (the fields the store uses). */
    @Serializable
    data class Found(
        @SerialName("full_name") val fullName: String,
        val owner: Owner,
        val description: String? = null,
        @SerialName("html_url") val htmlUrl: String = "",
        @SerialName("default_branch") val defaultBranch: String = GitHubRepo.HEAD,
        @SerialName("pushed_at") val pushedAt: String? = null,
        @SerialName("updated_at") val updatedAt: String? = null,
        @SerialName("stargazers_count") val stars: Int = 0,
        val archived: Boolean = false,
        val topics: List<String> = emptyList(),
        @kotlinx.serialization.Transient val host: CodeHost = CodeHost.GITHUB,
        /** The host's numeric id of the repository (0: unknown); [owner]'s is its `id`. */
        val id: Long = 0,
    ) {
        /** The ids to pin, when the host gave both. */
        val ids: RepoIds? get() = if (id > 0 && owner.id > 0) RepoIds(id.toString(), owner.id.toString()) else null

        val repo: GitHubRepo? get() = GitHubRepo.of(host, fullName)

        /** Where its manifest is read, on the default branch. */
        fun manifestUrl(): String? = repo?.raw(defaultBranch, "manifest.json")
    }

    @Serializable
    private data class SearchAnswer(val items: List<Found> = emptyList())

    fun parseSearch(text: String): List<Found> = ExtJson.decodeFromString(SearchAnswer.serializer(), text).items.filter { !it.archived && it.repo != null }

    @Serializable
    private data class GitLabProject(
        @SerialName("path_with_namespace") val path: String,
        val description: String? = null,
        @SerialName("web_url") val webUrl: String = "",
        @SerialName("default_branch") val defaultBranch: String? = null,
        @SerialName("last_activity_at") val lastActivityAt: String? = null,
        @SerialName("star_count") val stars: Int = 0,
        val archived: Boolean = false,
        val topics: List<String> = emptyList(),
        val id: Long = 0,
        val namespace: Owner? = null,
    )

    /** GitLab's `/api/v4/projects` answer (a JSON array). */
    fun parseGitLab(text: String): List<Found> =
        ExtJson.decodeFromString(kotlinx.serialization.builtins.ListSerializer(GitLabProject.serializer()), text).map {
            Found(it.path, Owner(it.path.substringBeforeLast('/'), it.namespace?.id ?: 0), it.description, it.webUrl, it.defaultBranch ?: GitHubRepo.HEAD,
                it.lastActivityAt, it.lastActivityAt, it.stars, it.archived, it.topics, CodeHost.GITLAB, it.id)
        }.filter { !it.archived && it.repo != null }

    @Serializable
    private data class ForgejoRepo(
        @SerialName("full_name") val fullName: String,
        val description: String? = null,
        @SerialName("html_url") val htmlUrl: String = "",
        @SerialName("default_branch") val defaultBranch: String? = null,
        @SerialName("updated_at") val updatedAt: String? = null,
        @SerialName("stars_count") val stars: Int = 0,
        val archived: Boolean = false,
        val empty: Boolean = false,
        val id: Long = 0,
        val owner: Owner? = null,
    )

    @Serializable
    private data class ForgejoAnswer(val data: List<ForgejoRepo> = emptyList())

    /** Codeberg's (Forgejo/Gitea) `/api/v1/repos/search` answer. */
    fun parseCodeberg(text: String): List<Found> =
        ExtJson.decodeFromString(ForgejoAnswer.serializer(), text).data.filter { !it.empty }.map {
            Found(it.fullName, Owner(it.fullName.substringBefore('/'), it.owner?.id ?: 0), it.description, it.htmlUrl, it.defaultBranch ?: GitHubRepo.HEAD,
                it.updatedAt, it.updatedAt, it.stars, it.archived, emptyList(), CodeHost.CODEBERG, it.id)
        }.filter { !it.archived && it.repo != null }

    /** [parseSearch], [parseGitLab] or [parseCodeberg] by [host]. */
    fun parse(host: CodeHost, text: String): List<Found> = when (host) {
        CodeHost.GITHUB -> parseSearch(text)
        CodeHost.GITLAB -> parseGitLab(text)
        CodeHost.CODEBERG -> parseCodeberg(text)
    }

    /** The default branch name out of Codeberg's repository API answer (null if absent). */
    fun parseDefaultBranch(text: String): String? = runCatching {
        (ExtJson.parseToJsonElement(text) as kotlinx.serialization.json.JsonObject)["default_branch"]?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
    }.getOrNull()?.takeIf { it.isNotBlank() }

    /** Pinning a repository: the numeric ids the host gives it, read from its API (one call at install, one per update check). */
    fun identityUrl(repo: GitHubRepo): String = when (repo.host) {
        CodeHost.GITHUB -> "https://api.github.com/repos/${repo.owner}/${repo.name}"
        CodeHost.GITLAB -> "https://gitlab.com/api/v4/projects/" + java.net.URLEncoder.encode("${repo.owner}/${repo.name}", "UTF-8")
        CodeHost.CODEBERG -> "https://codeberg.org/api/v1/repos/${repo.owner}/${repo.name}"
    }

    /**
     * The ids out of one repository's API answer: `id` and `owner.id` (GitHub, Codeberg), `id`
     * and `namespace.id` (GitLab: the user or group, stable when the project moves inside it);
     * null when either is missing.
     */
    fun parseIdentity(host: CodeHost, text: String): RepoIds? = runCatching {
        val o = ExtJson.parseToJsonElement(text) as kotlinx.serialization.json.JsonObject
        fun idOf(e: kotlinx.serialization.json.JsonElement?): String? =
            ((e as? kotlinx.serialization.json.JsonObject)?.get("id") as? kotlinx.serialization.json.JsonPrimitive)?.content?.takeIf { it.toLongOrNull()?.let { n -> n > 0 } == true }
        val repo = (o["id"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.takeIf { it.toLongOrNull()?.let { n -> n > 0 } == true }
        val owner = if (host == CodeHost.GITLAB) idOf(o["namespace"]) else idOf(o["owner"])
        if (repo != null && owner != null) RepoIds(repo, owner) else null
    }.getOrNull()

    /**
     * The store entry of a discovered repository, from its [manifest]: installed from GitHub
     * ([Catalog.Entry.repo]), its package built when the user taps Install. No sha256: GitHub
     * builds the archive, the app keeps the hash of what it installed.
     */
    fun entry(found: Found, manifest: Manifest): Catalog.Entry {
        val repo = found.repo!!
        return Catalog.Entry(
            id = manifest.id, name = manifest.name, version = manifest.version, versionCode = manifest.versionCode,
            apiVersion = manifest.apiVersion, author = manifest.author, description = manifest.description.ifBlank { found.description.orEmpty() },
            actions = manifest.actions, provides = manifest.provides, permissions = manifest.permissions,
            url = repo.archive(found.defaultBranch, tag = false), sha256 = "",
            homepage = manifest.homepage ?: found.htmlUrl.ifBlank { repo.page },
            iconUrl = repo.raw(found.defaultBranch, manifest.icon ?: "icon.png"),
            updatedAt = found.pushedAt ?: found.updatedAt, category = manifest.category, tags = manifest.tags,
            minAppVersion = manifest.minAppVersion, changelog = manifest.changelog,
            replaces = manifest.replaces, conflictsWith = manifest.conflictsWith, repo = repo.slug,
        )
    }
}

/** A repository's and its owner's numeric ids on its host (kept as text). */
@Serializable
data class RepoIds(val repo: String, val owner: String)
