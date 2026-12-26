package com.music.bitchord.extensions

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * One block an extension asked UMtify to draw on a surface it was
 * granted: a home section, a menu entry, a player button, a
 * track-info card. The shapes are Orpheon's — a hook answers a list
 * of blocks, a `section` groups child blocks under a title, a
 * `card`/`row`/`track` carries title/subtitle/image, a `button`
 * carries a label, a `text` carries prose — and any block may name
 * a tap `action` the app hands back to the extension's `tap` hook.
 *
 * Parsing is tolerant and total: a malformed block is dropped, never
 * thrown, because blocks render inside Home and menus that must not
 * break for one extension's bad answer. Counts, depth and text
 * lengths are capped here so the UI can draw whatever survives
 * without its own guards.
 */
data class ExtBlock(
    val type: String,
    val title: String = "",
    val subtitle: String = "",
    val text: String = "",
    val image: String? = null,
    val action: String? = null,
    val icon: String? = null,
    val uri: String? = null,
    /** A playable UMtify/YouTube video id, when the block states one. */
    val videoId: String? = null,
    val children: List<ExtBlock> = emptyList(),
) {
    /** Whether tapping this block should reach the extension's tap hook. */
    val tappable: Boolean get() = action != null || videoId != null

    companion object {
        const val MAX_BLOCKS = 60
        const val MAX_DEPTH = 3
        const val MAX_TEXT = 500

        private val VIDEO_ID = Regex("[A-Za-z0-9_-]{11}")

        /**
         * Parses a hook answer: a bare block list, or an object
         * wrapping one under `blocks` / `sections` / `items`.
         * Anything else — including null and garbage — is no blocks.
         */
        fun parseList(json: String?): List<ExtBlock> {
            if (json.isNullOrBlank()) return emptyList()
            val root = runCatching { ExtJson.parseToJsonElement(json) }.getOrNull()
                ?: return emptyList()
            val array = when (root) {
                is JsonArray -> root
                is JsonObject -> listOf("blocks", "sections", "items")
                    .firstNotNullOfOrNull { root[it] as? JsonArray }
                    ?: return emptyList()
                else -> return emptyList()
            }
            val budget = intArrayOf(MAX_BLOCKS)
            return array.mapNotNull { parse(it as? JsonObject, 0, budget) }
        }

        private fun parse(obj: JsonObject?, depth: Int, budget: IntArray): ExtBlock? {
            if (obj == null || depth > MAX_DEPTH || budget[0] <= 0) return null
            budget[0]--
            fun str(vararg keys: String): String? = keys.firstNotNullOfOrNull { key ->
                (obj[key] as? JsonPrimitive)?.takeIf { it.isString }
                    ?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            }
            val childrenRaw = listOf("blocks", "items", "children")
                .firstNotNullOfOrNull { obj[it] as? JsonArray }
            val children = childrenRaw
                ?.mapNotNull { parse(it as? JsonObject, depth + 1, budget) }
                .orEmpty()
            val title = str("title", "label", "name").orEmpty().take(MAX_TEXT)
            val text = str("text", "body").orEmpty().take(MAX_TEXT)
            val type = str("type")?.lowercase()
                ?: when {
                    children.isNotEmpty() -> "section"
                    text.isNotEmpty() && title.isEmpty() -> "text"
                    else -> "card"
                }
            val uri = str("uri", "url")
            val videoId = str("videoId", "video_id")?.takeIf { VIDEO_ID.matches(it) }
                ?: uri?.let { videoIdFromUri(it) }
            val block = ExtBlock(
                type = type,
                title = title,
                subtitle = str("subtitle", "description", "artist", "detail")
                    .orEmpty().take(MAX_TEXT),
                text = text,
                image = str("image", "cover", "thumbnail", "artwork", "iconUrl")
                    ?.takeIf { it.startsWith("https://") || it.startsWith("http://") },
                action = str("action", "tap", "id")?.take(120),
                icon = str("icon")?.take(40),
                uri = uri?.take(500),
                videoId = videoId,
                children = children,
            )
            // A block with nothing to draw and nothing to tap is noise.
            val drawable = block.title.isNotEmpty() || block.text.isNotEmpty() ||
                block.children.isNotEmpty() || block.image != null
            return block.takeIf { drawable }
        }

        /**
         * A video id only from URIs UMtify can actually play: its own
         * track URIs and YouTube watch forms. A Spotify (or any
         * other service's) track URI is not playable here and must
         * not be guessed into one.
         */
        internal fun videoIdFromUri(uri: String): String? {
            val trimmed = uri.trim()
            val candidate = when {
                trimmed.startsWith("umtify:track:") ->
                    trimmed.removePrefix("umtify:track:")
                trimmed.startsWith("youtube:track:") ->
                    trimmed.removePrefix("youtube:track:")
                trimmed.contains("youtube.com/watch") ->
                    trimmed.substringAfter("v=", "").substringBefore('&')
                trimmed.contains("youtu.be/") ->
                    trimmed.substringAfter("youtu.be/").substringBefore('?')
                        .substringBefore('&')
                trimmed.contains("music.youtube.com/watch") ->
                    trimmed.substringAfter("v=", "").substringBefore('&')
                else -> return null
            }
            return candidate.takeIf { VIDEO_ID.matches(it) }
        }
    }
}

/** Blocks from one extension, kept with their owner for tap routing. */
data class ExtBlockGroup(
    val extensionId: String,
    val extensionName: String,
    val blocks: List<ExtBlock>,
)

/**
 * Bounded TTL cache for block answers, so scrolling or recomposing
 * a surface never re-runs extension scripts. Keyed by surface,
 * input and the surface's refresh generation; an entry past its
 * TTL, or from an older generation, is a miss. Failures are cached
 * too (as no blocks) for the same TTL — a broken extension must
 * not be re-asked on every frame.
 */
class BlockQueryCache(
    private val ttlMs: Long = DEFAULT_TTL_MS,
    private val maxEntries: Int = MAX_ENTRIES,
) {
    private data class Entry(val atMs: Long, val groups: List<ExtBlockGroup>)

    private val entries = LinkedHashMap<String, Entry>()

    @Synchronized
    fun get(key: String, nowMs: Long): List<ExtBlockGroup>? {
        val entry = entries[key] ?: return null
        if (nowMs - entry.atMs > ttlMs) {
            entries.remove(key)
            return null
        }
        return entry.groups
    }

    @Synchronized
    fun put(key: String, groups: List<ExtBlockGroup>, nowMs: Long) {
        entries.remove(key)
        entries[key] = Entry(nowMs, groups)
        while (entries.size > maxEntries) {
            entries.remove(entries.keys.first())
        }
    }

    @Synchronized
    fun clear() = entries.clear()

    companion object {
        const val DEFAULT_TTL_MS = 60_000L
        const val MAX_ENTRIES = 64
    }
}
