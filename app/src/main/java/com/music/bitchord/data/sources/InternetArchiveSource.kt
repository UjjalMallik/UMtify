package com.music.bitchord.data.sources

import com.music.bitchord.data.model.Song
import com.music.bitchord.data.sources.builtin.InternetArchiveProvider

class InternetArchiveSource(
    override val config: SourceConfig,
) : MusicSource, SourceRegistry.ConfigBacked {

    override val configId: String get() = config.id
    override val kind: SourceKind get() = SourceKind.INTERNET_ARCHIVE
    override val displayName: String get() = config.label.ifBlank { SourceKind.INTERNET_ARCHIVE.label }

    override suspend fun health(): SourceHealth = SourceHealth.Ok()

    override suspend fun search(
        query: String,
        limit: Int,
        waitForAll: Boolean,
        request: StreamRequest?,
    ): List<Song> {
        val songs = InternetArchiveProvider.searchTracks(query, limit)
        return songs.map { song ->
            song.copy(videoId = SourceRegistry.trackKey(config.id, song.videoId))
        }
    }

    override suspend fun stream(trackId: String, request: StreamRequest): SourceStream? {
        if (trackId.startsWith("http://") || trackId.startsWith("https://")) {
            return SourceStream(
                url = trackId,
                // Codec only from the URL's own extension;
                // depth/rate/kbps unstated stay unknown.
                format = StreamFormat(
                    codec = trackId.substringBefore('?')
                        .substringAfterLast('.').lowercase()
                        .takeIf { it in setOf("flac", "wav", "mp3", "ogg", "opus", "m4a", "aac") },
                ),
                sourceName = "Archive.org",
            )
        }
        return InternetArchiveProvider.resolveStream(trackId, "", null)
    }
}
