/*
 * Ported from Orpheon (https://github.com/kota-zo/Orpheon),
 * base/extensions/src/main/kotlin/app/myspoti/extensions/SpotifyHosts.kt, GPL-3.0.
 */
package com.music.bitchord.extensions

/** Spotify's servers: never open to extensions, whatever their manifest lists (network or media hosts). */
object SpotifyHosts {
    private val DOMAINS = listOf("spotify.com", "spotifycdn.com", "scdn.co", "spotify.net", "spotify.link", "spotilocal.com")

    fun isSpotify(host: String): Boolean {
        val h = host.lowercase().trimEnd('.')
        return DOMAINS.any { h == it || h.endsWith(".$it") }
    }
}

/**
 * The app's own sign-in hosts (Google / YouTube). An extension auth page
 * must never load on these: the WebView cookie jar is the app's, so a
 * page there would ride the listener's signed-in session — the same
 * reason Spotify addresses are refused above.
 */
object AppSessionHosts {
    private val DOMAINS = listOf(
        "google.com", "googleapis.com", "gstatic.com", "googleusercontent.com",
        "youtube.com", "youtu.be", "ytimg.com", "ggpht.com",
    )

    fun isAppSessionHost(host: String): Boolean {
        val h = host.lowercase().trimEnd('.')
        return DOMAINS.any { h == it || h.endsWith(".$it") }
    }
}
