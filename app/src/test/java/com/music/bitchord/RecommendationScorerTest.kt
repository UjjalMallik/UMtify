package com.music.bitchord

import com.music.bitchord.playback.smart.RecommendationScorer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecommendationScorerTest {

    private val bengaliTaste = RecommendationScorer.TasteSnapshot(
        trackScores = mapOf("known" to 30.0),
        artistScores = mapOf("habib wahid" to 40.0, "arijit singh" to 10.0),
        languageScores = mapOf("bengali" to 20.0),
        playCounts = mapOf("known" to 50),
        likedIds = setOf("liked"),
        dislikedIds = setOf("disliked"),
        recentlySkippedIds = setOf("skipped"),
        primaryLanguage = "bengali",
        allowedLanguages = setOf("bengali", "hindi"),
    )

    private fun candidate(
        id: String,
        artist: String = "someone",
        language: String? = null,
        rank: Int = 0,
    ) = RecommendationScorer.Candidate(id, artist, language, rank)

    @Test
    fun dislikedAndSkippedAreExcludedNotPenalized() {
        assertNull(RecommendationScorer.score(candidate("disliked"), bengaliTaste, 2026))
        assertNull(RecommendationScorer.score(candidate("skipped"), bengaliTaste, 2026))
        val ranked = RecommendationScorer.rank(
            listOf(candidate("disliked"), candidate("ok"), candidate("skipped")),
            bengaliTaste,
            2026,
        )
        assertEquals(listOf("ok"), ranked.map { it.videoId })
    }

    @Test
    fun regionalLanguageMatchBeatsGenericSourceOrder() {
        val generic = candidate("generic", language = "english", rank = 0)
        val bengali = candidate("bn", artist = "habib wahid", language = "bengali", rank = 5)
        val ranked = RecommendationScorer.rank(listOf(generic, bengali), bengaliTaste, 2026)
        assertEquals("bn", ranked.first().videoId)
    }

    @Test
    fun unknownLanguageIsNeutralNotEnglish() {
        val unknown = RecommendationScorer.score(candidate("u", language = null), bengaliTaste, 2026)!!
        val english = RecommendationScorer.score(candidate("e", language = "english"), bengaliTaste, 2026)!!
        assertTrue(unknown > english)
    }

    @Test
    fun componentsAreCapped() {
        val huge = bengaliTaste.copy(
            artistScores = mapOf("habib wahid" to 10_000.0),
            trackScores = mapOf("known" to 10_000.0),
            playCounts = mapOf("known" to 100_000),
        )
        val score = RecommendationScorer.score(
            candidate("known", artist = "habib wahid", language = "bengali"),
            huge,
            2026,
        )!!
        // 30 source + 25 artist + 20 track + 12 plays + 15 language + 8 lang score
        assertTrue(score <= 110.0)
    }

    @Test
    fun likedAndNoveltySignalsApply() {
        val liked = RecommendationScorer.score(candidate("liked"), bengaliTaste, 2026)!!
        val plain = RecommendationScorer.score(
            candidate("known"),
            bengaliTaste.copy(trackScores = emptyMap(), playCounts = emptyMap()),
            2026,
        )!!
        assertTrue(liked > plain)
    }

    @Test
    fun albumScoreRewardsTasteArtistAndRecency() {
        val fresh = RecommendationScorer.albumScore(
            "habib wahid", "bengali", 2026, 3, bengaliTaste, 2026,
        )
        val stale = RecommendationScorer.albumScore(
            "stranger", "english", 2015, 0, bengaliTaste, 2026,
        )
        assertTrue(fresh > stale)
    }
}
