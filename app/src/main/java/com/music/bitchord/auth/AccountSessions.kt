package com.music.bitchord.auth

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/** A Google login kept independently from every other captured login. */
data class GoogleAccountSession(
    val accountId: String,
    val cookie: String,
    val name: String = "",
    val email: String = "",
    val profiles: List<YouTubeProfile> = emptyList(),
    val activeProfileId: String? = null,
)

/** One Personal or Brand identity available under a Google login. */
data class YouTubeProfile(
    val profileId: String,
    val name: String,
    val handle: String = "",
    val avatar: String? = null,
    val pageId: String? = null,
    val dataSyncId: String? = null,
    val authUser: String? = null,
    val isBrandAccount: Boolean = false,
)

/** Stable selector/swipe order: account insertion order, then profile order. */
fun flattenedProfiles(accounts: List<GoogleAccountSession>): List<Pair<String, String>> =
    accounts.flatMap { account -> account.profiles.map { account.accountId to it.profileId } }

fun adjacentProfile(
    accounts: List<GoogleAccountSession>, accountId: String?, profileId: String?, forward: Boolean,
): Pair<String, String>? {
    val items = flattenedProfiles(accounts)
    val index = items.indexOf(accountId to profileId)
    return items.getOrNull(index + if (forward) 1 else -1)
}

internal fun sessionId(cookie: String, dataSyncId: String?): String =
    dataSyncId?.takeIf { it.isNotBlank() } ?: sha256(cookie).take(24)

internal fun profileId(pageId: String?, dataSyncId: String?, name: String): String =
    pageId ?: dataSyncId ?: "profile:${sha256(name).take(16)}"

private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
    .digest(value.toByteArray())
    .joinToString("") { "%02x".format(it) }

internal fun List<GoogleAccountSession>.toJson(): String = JSONArray().apply {
    forEach { session ->
        put(JSONObject().apply {
            put("id", session.accountId); put("cookie", session.cookie)
            put("name", session.name); put("email", session.email)
            put("activeProfileId", session.activeProfileId)
            put("profiles", JSONArray().apply {
                session.profiles.forEach { profile -> put(JSONObject().apply {
                    put("id", profile.profileId); put("name", profile.name)
                    put("handle", profile.handle); put("avatar", profile.avatar)
                    put("pageId", profile.pageId); put("dataSyncId", profile.dataSyncId)
                    put("authUser", profile.authUser); put("brand", profile.isBrandAccount)
                }) }
            })
        })
    }
}.toString()

/** Parsed registry plus whether the stored value was damaged. */
internal data class SessionsParse(
    val sessions: List<GoogleAccountSession>,
    /** Raw value existed but did not fully decode: back it up, never
     *  silently overwrite it with the partial/empty result. */
    val corrupt: Boolean,
)

/**
 * Tolerant per-entry decode. The old whole-array runCatching turned
 * one damaged entry into an empty registry, which the legacy-cookie
 * migration then persisted over every account. Now good entries
 * survive, bad ones are skipped and reported as corruption so the
 * caller can back the raw value up before anything overwrites it.
 */
internal fun sessionsFromJsonResult(raw: String?): SessionsParse {
    if (raw.isNullOrBlank()) return SessionsParse(emptyList(), corrupt = false)
    val root = runCatching { JSONArray(raw) }.getOrNull()
        ?: return SessionsParse(emptyList(), corrupt = true)
    var corrupt = false
    val sessions = buildList {
        for (index in 0 until root.length()) {
            val session = runCatching {
                val item = root.getJSONObject(index)
                val cookie = item.optString("cookie")
                if (cookie.isBlank()) {
                    corrupt = true
                    return@runCatching null
                }
                val profiles = item.optJSONArray("profiles") ?: JSONArray()
                GoogleAccountSession(
                    accountId = item.optString("id").ifBlank { sessionId(cookie, null) },
                    cookie = cookie,
                    name = item.optString("name"), email = item.optString("email"),
                    activeProfileId = item.optString("activeProfileId").ifBlank { null },
                    profiles = buildList {
                        for (p in 0 until profiles.length()) {
                            val profile = runCatching {
                                val value = profiles.getJSONObject(p)
                                val name = value.optString("name")
                                YouTubeProfile(
                                    profileId = value.optString("id")
                                        .ifBlank { profileId(null, null, name) },
                                    name = name, handle = value.optString("handle"),
                                    avatar = value.optString("avatar").ifBlank { null },
                                    pageId = value.optString("pageId").ifBlank { null },
                                    dataSyncId = value.optString("dataSyncId")
                                        .ifBlank { null },
                                    authUser = value.optString("authUser")
                                        .ifBlank { null },
                                    isBrandAccount = value.optBoolean("brand"),
                                )
                            }.getOrNull()
                            if (profile == null) corrupt = true else add(profile)
                        }
                    },
                )
            }.getOrNull()
            if (session == null) {
                if (root.optJSONObject(index)?.optString("cookie").isNullOrBlank()) {
                    corrupt = true
                }
            } else {
                add(session)
            }
        }
    }
    return SessionsParse(sessions, corrupt)
}

internal fun sessionsFromJson(raw: String?): List<GoogleAccountSession> =
    sessionsFromJsonResult(raw).sessions
