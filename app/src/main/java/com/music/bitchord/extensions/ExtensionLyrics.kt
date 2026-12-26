package com.music.bitchord.extensions

import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.LyricWord

/**
 * Bridges Orpheon lyrics answers into UMtify's lyric model. UMtify lines
 * carry no per-line translation/romanization/voice fields, so those are
 * dropped here.
 */
object ExtensionLyrics {

    fun trackInfo(
        id: String,
        title: String,
        artist: String,
        album: String?,
        durationMs: Long,
        isrc: String? = null,
        uri: String = "",
    ): TrackInfo = TrackInfo(
        id = isrc ?: id,
        uri = uri,
        title = title,
        artist = artist,
        artists = artist.split(',', '&').map { it.trim() }.filter { it.isNotBlank() }
            .ifEmpty { listOf(artist) },
        album = album.orEmpty(),
        durationMs = durationMs,
        isrc = isrc,
    )

    /** First usable provider answer, in installed order, as UMtify lines. */
    suspend fun lyrics(track: TrackInfo): List<LyricLine>? {
        val answers = ExtensionManager.queryLyrics(track)
        // Prefer a word-synced answer, then a line-synced one, then plain.
        val best = answers.firstOrNull { (_, r) -> r.wordSynced }
            ?: answers.firstOrNull { (_, r) -> r.synced }
            ?: answers.firstOrNull()
            ?: return null
        return best.second.toLyricLines()
    }

    fun LyricsResult.toLyricLines(): List<LyricLine> = lines.mapIndexed { index, line ->
        val nextStart = lines.getOrNull(index + 1)?.startMs
        LyricLine(
            timeMs = line.startMs,
            text = line.text,
            words = line.words.orEmpty().mapIndexed { wi, word ->
                val wordNext = line.words?.getOrNull(wi + 1)?.startMs
                LyricWord(
                    startMs = word.startMs,
                    endMs = word.endMs ?: wordNext ?: line.endMs ?: nextStart
                        ?: (word.startMs + 1_000L),
                    text = word.text,
                )
            },
            sungUntilMs = line.endMs,
            background = line.background?.takeIf { it.isNotBlank() }
                ?.let { LyricLine(timeMs = line.startMs, text = it) },
        )
    }
}
