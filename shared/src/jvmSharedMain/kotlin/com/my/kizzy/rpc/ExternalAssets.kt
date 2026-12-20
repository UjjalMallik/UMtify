package com.my.kizzy.rpc

import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

private val externalAssetJson = Json { ignoreUnknownKeys = true }

/**
 * imageUrl -> mirrored `mp:` path, so replaying a track (or pausing and
 * resuming it) does not re-POST the same artwork to Discord every
 * presence update. Keyed with the application id as well: the mirrored
 * path is minted per application, so the same URL under a different app
 * is a different asset. Access-ordered LRU, capped; guarded by its own
 * monitor because presence updates can overlap.
 */
private val externalAssetCache =
    object : LinkedHashMap<String, String>(64, 0.75f, /* accessOrder = */ true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, String>,
        ): Boolean = size > 64
    }

@Serializable
private data class ExternalAssetResponse(
    val url: String? = null,
    @SerialName("external_asset_path")
    val externalAssetPath: String? = null,
)

suspend fun fetchExternalAsset(
    client: HttpClient,
    applicationId: String,
    token: String,
    imageUrl: String,
    userAgent: String? = null,
    superPropertiesBase64: String? = null,
): String? {
    if (imageUrl.startsWith("mp:")) return imageUrl
    val cacheKey = "$applicationId\n$imageUrl"
    synchronized(externalAssetCache) { externalAssetCache[cacheKey] }?.let { return it }
    val api = "https://discord.com/api/v9/applications/$applicationId/external-assets"
    val mirrored = runCatching {
        val response = client.post(api) {
            header("Authorization", token)
            header("User-Agent", userAgent ?: "Discord-Android/314013;RNA")
            if (superPropertiesBase64 != null) header("X-Super-Properties", superPropertiesBase64)
            header("Content-Type", "application/json")
            setBody("{\"urls\":[\"$imageUrl\"]}")
        }
        val text = response.body<String>()
        val list = externalAssetJson.decodeFromString<List<ExternalAssetResponse>>(text)
        list.firstOrNull()?.externalAssetPath?.let { "mp:$it" }
    }.getOrNull()
    if (mirrored != null) {
        synchronized(externalAssetCache) { externalAssetCache[cacheKey] = mirrored }
    }
    return mirrored
}
