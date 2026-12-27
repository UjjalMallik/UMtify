/*
 * Ported from Orpheon (https://github.com/kota-zo/Orpheon),
 * base/extensions/src/main/kotlin/app/myspoti/extensions/Outcome.kt, GPL-3.0.
 */
package com.music.bitchord.extensions

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

sealed class Outcome {
    abstract val key: String
    open val detail: String? get() = null

    object Found : Outcome() { override val key = "found" }
    data class NotFound(override val detail: String? = null) : Outcome() { override val key = "not-found" }
    data class SignIn(override val detail: String? = null) : Outcome() { override val key = "sign-in" }
    data class RateLimited(val retryAfterMs: Long? = null, override val detail: String? = null) : Outcome() { override val key = "rate-limited" }
    data class QualityUnavailable(val available: List<String> = emptyList(), override val detail: String? = null) : Outcome() { override val key = "quality-unavailable" }
    data class ServerDown(val untilMs: Long? = null, override val detail: String? = null) : Outcome() { override val key = "server-down" }
    data class Network(override val detail: String? = null) : Outcome() { override val key = "network" }
    data class Skipped(override val detail: String? = null) : Outcome() { override val key = "skipped" }
    data class Bug(override val detail: String? = null) : Outcome() { override val key = "bug" }

    val counts: Boolean get() = this is Bug
    val silent: Boolean get() = this is Skipped || this is Network || this is RateLimited || this is ServerDown || this is SignIn

    fun describe(): String = key + (detail?.let { ": $it" } ?: "") + when (this) {
        is RateLimited -> retryAfterMs?.let { " (retry after $it ms)" } ?: ""
        is ServerDown -> untilMs?.let { " (until $it)" } ?: ""
        is QualityUnavailable -> if (available.isEmpty()) "" else " (has ${available.joinToString()})"
        else -> ""
    }

    companion object {
        const val MAX_DETAIL = 120
        private const val MAX_AVAILABLE = 10
        val HOOKS = setOf(Hook.AUDIO_SOURCE, Hook.DOWNLOAD_SOURCE, Hook.LYRICS)

        fun parse(hook: Hook, json: String, now: Long = System.currentTimeMillis()): Outcome? {
            if (hook !in HOOKS) return null
            val o = runCatching { ExtJson.parseToJsonElement(json) as? JsonObject }.getOrNull() ?: return null
            val rawName = (o["outcome"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.lowercase()
            // A clean empty may name itself without an outcome
            // field at all: {notFoundReason: "no catalogue hit"}
            // (beside an empty files list, or alone). Only the
            // explicit key infers not-found; a stray reason/detail
            // on a real answer must not discard that answer.
            if (rawName == null) {
                return hookNotFoundReason(o, explicitOnly = true)
                    ?.let { NotFound(it) }
            }
            // "not-found: no catalogue hit" carries its reason in
            // the outcome value itself.
            val name = rawName.substringBefore(':').trim()
            val inlineReason = rawName.substringAfter(':', "")
                .replace(Regex("\\s+"), " ").trim()
                .replace(";", ",").replace("(", "").replace(")", "")
                .take(MAX_DETAIL).trim().ifBlank { null }
            fun long(k: String) = (o[k] as? JsonPrimitive)?.let { p -> p.longOrNull ?: p.contentOrNull?.toDoubleOrNull()?.toLong() }?.takeIf { it >= 0 }
            val detail = hookNotFoundReason(o) ?: inlineReason
            return when (name) {
                "found", "ok", "success" -> Found
                "skipped" -> Skipped(detail)
                "not-found", "notfound", "none" -> NotFound(detail)
                "sign-in", "signin" -> SignIn(detail)
                "rate-limited", "ratelimited" -> RateLimited(long("retryAfterMs"), detail)
                "quality-unavailable" -> QualityUnavailable(
                    (o["available"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.take(40)?.ifBlank { null } }.take(MAX_AVAILABLE),
                    detail,
                )
                "server-down" -> ServerDown(long("untilMs") ?: long("retryAfterMs")?.let { now + it }, detail)
                "network" -> Network(detail)
                "error", "bug" -> Bug(detail ?: "the extension said it failed")
                else -> Bug("${hook.key}: unknown outcome \"${name.take(40)}\"")
            }
        }

        fun of(e: ExtensionException): Outcome {
            val m = e.message ?: e.javaClass.simpleName
            return when {
                e is ExtensionBusy -> Skipped("busy: $m")
                e is ExtensionFault -> Bug(m)
                e is ExtensionTimeout -> Network("timeout: $m")
                networkError(m) -> Network(m)
                else -> Bug(m)
            }
        }

        private val REFUSALS = listOf(
            "is a local address", "not in this extension's network hosts", "https only", "not a URL", "no host in",
            "unreadable request", "is not allowed",
        )

        internal fun networkError(message: String): Boolean {
            val at = message.indexOf("http: ")
            if (at < 0) return false
            val rest = message.substring(at + 6)
            return REFUSALS.none { rest.contains(it, ignoreCase = true) }
        }
    }
}
