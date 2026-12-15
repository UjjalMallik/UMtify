package com.music.bitchord.data.model

/** Shared classification guardrails for podcast searches and the Library shelf. */
object PodcastContentFilter {
    private val musicLabels = listOf(
        "t-series",
        "sony music",
        "zee music",
        "yrf",
        "saregama",
        "tips",
        "svf",
        "cinemawala music",
        "coke studio",
    ).map { Regex("""\b${Regex.escape(it)}\b""", RegexOption.IGNORE_CASE) }
    private val musicTitleMarkers = listOf(
        "(from \"",
        "official video",
        "lyrical",
        "remix",
        "cover",
        "unplugged",
        "jukebox",
        "mashup",
    )
    private val podcastTextMarker = Regex("""\bpodcast\b|\bep\.""", RegexOption.IGNORE_CASE)

    fun isExcluded(title: String, artistOrChannel: String): Boolean {
        val titleText = title.lowercase()
        return musicTitleMarkers.any { titleText.contains(it) } ||
            musicLabels.any { it.containsMatchIn(artistOrChannel) }
    }

    fun isPodcastSong(song: Song): Boolean =
        !isExcluded(song.title, song.artist) &&
            (song.isPodcast || podcastTextMarker.containsMatchIn("${song.title} ${song.artist}"))

    fun isPodcastShelfItem(item: ShelfItem): Boolean {
        if (isExcluded(item.title, item.subtitle)) return false
        return item.isPodcast ||
            item.browseId?.startsWith("MPSP") == true ||
            item.title.equals("New Episodes", ignoreCase = true)
    }
}
