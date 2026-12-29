package com.music.bitchord.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateOf
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.settings.LibraryViewType
import com.music.bitchord.download.Downloads
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** The shared pages' settings and downloads, answered from the phone's own stores. */
object AndroidAppUiHost : AppUiHost {
    override val swipeToPlayNext = AppSettings.swipeToPlayNext
    override val homeRecentsViewType = AppSettings.homeRecentsViewType
    override fun setHomeRecentsViewType(value: LibraryViewType) = AppSettings.setHomeRecentsViewType(value)
    override val pinnedPlaylists = AppSettings.pinnedPlaylists
    override val librarySort = AppSettings.librarySort

    /**
     * The downloaded ids as snapshot state, bridged from [Downloads.saved]
     * exactly once. Every row used to collect the whole saved map itself, so
     * one download landing recomposed every row on screen to re-ask a
     * question whose answer had changed for exactly one of them. The keys
     * are mapped and de-duplicated before the bridge, so a record whose uri
     * merely moved does not cross it at all.
     */
    private val savedIds = mutableStateOf(Downloads.saved.value.keys)

    init {
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            Downloads.saved
                .map { it.keys }
                .distinctUntilChanged()
                .collect { savedIds.value = it }
        }
    }

    /**
     * A live view over [savedIds]. [contains] — the only question a row
     * asks — reads through a derived state, so a row is invalidated only
     * when its own track's membership flips, not when any download lands.
     * Whole-set reads ([size], iteration) subscribe to the set itself, as
     * they should: their answer really does change with every download.
     */
    private val liveDownloadedIds = object : AbstractSet<String>() {
        override val size: Int get() = savedIds.value.size

        override fun contains(element: String): Boolean =
            derivedStateOf { element in savedIds.value }.value

        override fun iterator(): Iterator<String> = savedIds.value.toList().iterator()
    }

    @Composable
    override fun downloadedIds(): Set<String> = liveDownloadedIds
}
