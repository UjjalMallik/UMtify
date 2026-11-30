/*
 * Ported from Orpheon (https://github.com/kota-zo/Orpheon),
 * base/extensions/src/main/kotlin/app/myspoti/extensions/UiStyle.kt, GPL-3.0.
 */
package com.music.bitchord.extensions

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

@Serializable
data class UiStyle(
    val colors: Map<String, String> = emptyMap(),
    val hide: List<String> = emptyList(),
    val order: Map<String, List<String>> = emptyMap(),
    val styles: Map<String, Map<String, JsonElement>> = emptyMap(),
    val blocks: Map<String, JsonElement> = emptyMap(),
) {
    fun problems(): List<String> = buildList {
        if (colors.isEmpty() && hide.isEmpty() && order.isEmpty() && styles.isEmpty() && blocks.isEmpty())
            add("ui: nothing to change (colors, hide, order, styles or blocks)")
        colors.forEach { (k, v) -> if (k in COLORS && argb(v) == null) add("ui.colors.$k \"$v\": a colour like #1ED760 or #CC1ED760") }
        if (hide.size > 20) add("ui.hide: 20 parts at most")
        order[NAV]?.let { tabs ->
            if (tabs.toSet() != NAV_TABS.toSet() || tabs.size != NAV_TABS.size) add("ui.order.nav: each of ${NAV_TABS.joinToString()} once")
        }
        styles[TEXT]?.get(SCALE)?.let { s ->
            val v = (s as? JsonPrimitive)?.doubleOrNull
            if (v == null || v < MIN_SCALE || v > MAX_SCALE) add("ui.styles.text.scale: a number from $MIN_SCALE to $MAX_SCALE")
        }
    }

    fun warnings(): List<String> = buildList {
        (colors.keys - COLORS).forEach { add("ui.colors.$it: unknown (known: ${COLORS.joinToString()}), ignored") }
        hide.filter { UiPart.of(it) == null }.forEach { add("ui.hide \"$it\": unknown, ignored") }
        (order.keys - NAV).forEach { add("ui.order.$it: unknown (known: $NAV), ignored") }
        (styles.keys - TEXT).forEach { add("ui.styles.$it: unknown selector (known: $TEXT), ignored") }
        styles[TEXT]?.keys?.minus(SCALE)?.forEach { add("ui.styles.text.$it: unknown property (known: $SCALE), ignored") }
        (blocks.keys - HOME).forEach { add("ui.blocks.$it: unknown place (known: $HOME), ignored") }
    }

    companion object {
        const val ACCENT = "accent"
        const val BACKGROUND = "background"
        const val SURFACE = "surface"
        val COLORS = setOf(ACCENT, BACKGROUND, SURFACE)
        const val NAV = "nav"
        val NAV_TABS = listOf("home", "search", "library")
        const val TEXT = "text"
        const val SCALE = "scale"
        const val HOME = "home"
        const val MIN_SCALE = 0.85
        const val MAX_SCALE = 1.3
        const val MAX_BACKGROUND_LUMINANCE = 0.2
        private val HEX = Regex("^#([0-9A-Fa-f]{6}|[0-9A-Fa-f]{8})$")

        fun argb(text: String): Int? {
            if (!HEX.matches(text)) return null
            val v = text.substring(1).toLong(16)
            return (if (text.length == 7) v or 0xFF000000 else v).toInt()
        }

        fun luminance(argb: Int): Double {
            fun ch(shift: Int): Double {
                val c = ((argb shr shift) and 0xFF) / 255.0
                return if (c <= 0.03928) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4)
            }
            return 0.2126 * ch(16) + 0.7152 * ch(8) + 0.0722 * ch(0)
        }
    }
}

enum class UiPart(val key: String) {
    HOME_DJ("home.dj"),
    PLAYER_LYRICS_CARD("player.lyrics-card"),
    PLAYER_SOURCE("player.source"),
    PLAYER_CAPSULE("player.capsule");

    companion object {
        fun of(key: String) = entries.firstOrNull { it.key == key }
    }
}
