package com.music.bitchord.ui.screens

import java.util.Locale

/**
 * Top Spotify-style category filter chips displayed at the top of the Home screen.
 */
enum class HomeMusicCategory(
    val id: String,
    val label: String,
    val subtitle: String,
) {
    ALL("all", "All", "Everything tailored for you"),
    MUSIC("music", "Music", "Tracks, albums & new releases"),
    MIXES("mixes", "Mixes", "Personalized mixes & radio stations"),
    ARTISTS("artists", "Artists", "Your favorite artists & This Is collections"),
}

/**
 * Shelf classification rules for [HomeMusicCategory] so tapping a chip
 * smoothly filters the visible Home shelves without extra network latency.
 */
object HomeCategoryFilterRules {

    fun matchesShelf(category: HomeMusicCategory, shelfTitle: String): Boolean {
        if (category == HomeMusicCategory.ALL) return true
        val t = shelfTitle.trim().lowercase(Locale.ROOT)
        return when (category) {
            HomeMusicCategory.ALL -> true
            HomeMusicCategory.MUSIC -> {
                t == "recents" ||
                    t == "quick picks" ||
                    t == "listen again" ||
                    t == "recommended for today" ||
                    t == "recommended for you" ||
                    t == "popular albums and singles" ||
                    t == "new releases" ||
                    t == "albums & singles" ||
                    t == "new albums & singles" ||
                    t == "discover" ||
                    t == "forgotten favorites" ||
                    t == "from your library" ||
                    t == "recommended music videos" ||
                    (!isMixShelfTitle(t) && !isArtistShelfTitle(t))
            }
            HomeMusicCategory.MIXES -> isMixShelfTitle(t)
            HomeMusicCategory.ARTISTS -> isArtistShelfTitle(t)
        }
    }

    private fun isMixShelfTitle(t: String): Boolean =
        t == "your top mixes" ||
            t == "recommended stations" ||
            t == "popular radio" ||
            t.contains("mix") ||
            t.contains("radio") ||
            t.contains("station") ||
            t.contains("morning energy") ||
            t.contains("afternoon flow") ||
            t.contains("evening chill") ||
            t.contains("late night")

    private fun isArtistShelfTitle(t: String): Boolean =
        t == "your favorite artists" ||
            t == "your top artists" ||
            t == "top artists" ||
            t == "best of artists" ||
            t.contains("this is") ||
            t.contains("artists on the rise")
}
