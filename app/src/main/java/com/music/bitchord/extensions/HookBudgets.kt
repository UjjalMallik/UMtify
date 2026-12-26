/*
 * Ported from Orpheon (https://github.com/kota-zo/Orpheon),
 * base/extensions/src/main/kotlin/app/myspoti/extensions/HookBudgets.kt, GPL-3.0.
 */
package com.music.bitchord.extensions

object HookBudgets {
    const val LYRICS = 8_000L
    const val ROMANIZE = 8_000L
    const val AUDIO = 15_000L
    const val DOWNLOAD = 30_000L
    const val BLOCKS = 3_000L
    const val PAGE = 5_000L
    const val STATUS = 5_000L
    const val TRACK = 3_000L
    const val ONLINE = 30_000L
    const val SETTING = 30_000L
    // The auth event handler exchanges the grant/code over HTTP;
    // the user's time on the page itself is never inside a budget.
    const val AUTH = 30_000L
    // A track/playback/queue listener may scrobble or sync over
    // HTTP; the 3s block budget would cut that off mid-request.
    const val EVENT = 15_000L

    fun of(hook: Hook): Long = when (hook) {
        Hook.LYRICS -> LYRICS
        Hook.LYRICS_ROMANIZE -> ROMANIZE
        Hook.AUDIO_SOURCE -> AUDIO
        Hook.DOWNLOAD_SOURCE -> DOWNLOAD
        Hook.PAGE -> PAGE
        Hook.STATUS -> STATUS
        Hook.TRACK_INFO, Hook.HOME, Hook.SEARCH, Hook.MENU, Hook.PLAYER, Hook.MESSAGE, Hook.TAP -> BLOCKS
    }
}
