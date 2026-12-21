package com.music.bitchord.extensions

import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.LyricWord

/**
 * Bridges Orpheon lyrics answers into UMtify's lyric model. UMtify lines
 * carry no per-line translation/romanization/voice fields, so those are
 * dropped here; romanization arrives through the romanize post-pass instead.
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

    /**
     * Romanize post-pass through enabled `lyrics-romanize` extensions.
     * Returns the rebuilt lines, or null when no extension answered (the
     * caller then falls back to the built-in romanizer). Lines no provider
     * answered keep their original text.
     */
    suspend fun romanize(
        track: TrackInfo,
        lines: List<LyricLine>,
        language: String?,
    ): List<LyricLine>? {
        if (ExtensionManager.activeRomanizeExtensions().isEmpty()) return null
        val wanted = Romanize.wanted(lines, { it.text }, { false })
        if (wanted.isEmpty()) return null
        val answers = ExtensionManager.queryRomanize(track, language, wanted)
        if (answers.isEmpty()) return null
        return lines.mapIndexed { index, line ->
            val romanized = answers[index] ?: return@mapIndexed line
            line.copy(
                text = romanized,
                words = if (line.words.isEmpty()) {
                    emptyList()
                } else {
                    listOf(
                        LyricWord(
                            startMs = line.words.first().startMs,
                            endMs = line.words.last().endMs,
                            text = romanized,
                        ),
                    )
                },
                timingSource = line.takeIf { it.isWordSynced },
            )
        }
    }
}
