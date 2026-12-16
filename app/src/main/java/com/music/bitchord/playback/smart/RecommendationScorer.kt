package com.music.bitchord.playback.smart

import kotlin.math.ln1p
import kotlin.math.min

/**
 * One pure scoring function for every recommendation surface (Up Next,
 * Mixed/Trending/Discover, mood results, Auto Mix novelty).
 *
 * Components are normalized and capped so no single signal can dominate:
 * source position used to contribute up to 100 points while taste
 * contributed a few, and play counts were counted twice (stats + affinity).
 * Here each signal has a ceiling, completion/skip/like/dislike evidence is
 * explicit, and a disliked or recently-skipped track is excluded outright
 * rather than merely penalized into still appearing.
 */
object RecommendationScorer {

    /** Immutable taste evidence, built once per refresh. */
    data class TasteSnapshot(
        val trackScores: Map<String, Double> = emptyMap(),
        val artistScores: Map<String, Double> = emptyMap(),
        val languageScores: Map<String, Double> = emptyMap(),
        val playCounts: Map<String, Int> = emptyMap(),
        val likedIds: Set<String> = emptySet(),
        val dislikedIds: Set<String> = emptySet(),
        val recentlySkippedIds: Set<String> = emptySet(),
        val primaryLanguage: String? = null,
        val allowedLanguages: Set<String> = emptySet(),
    )

    data class Candidate(
        val videoId: String,
        val artistKey: String,
        val language: String? = null,
        val sourceRank: Int = 0,
        val seedArtistMatch: Boolean = false,
        val moodMatch: Boolean = false,
        val releaseYear: Int? = null,
        val isVideo: Boolean = false,
        val lossless: Boolean = false,
    )

    /** Score for [candidate], or null when it must not be recommended. */
    fun score(candidate: Candidate, taste: TasteSnapshot, currentYear: Int): Double? {
        if (candidate.videoId in taste.dislikedIds) return null
        if (candidate.videoId in taste.recentlySkippedIds) return null

        var score = 0.0
        // Source position: a gentle prior, not the whole ranking.
        score += (30.0 - candidate.sourceRank * 0.6).coerceAtLeast(0.0)
        if (candidate.seedArtistMatch) score += 18.0
        if (candidate.moodMatch) score += 8.0
        // Artist/track affinity, capped.
        score += min((taste.artistScores[candidate.artistKey] ?: 0.0).coerceAtLeast(0.0), 25.0)
        score += min((taste.trackScores[candidate.videoId] ?: 0.0).coerceAtLeast(0.0), 20.0)
        // Play count, logarithmic and capped (counted once).
        val plays = taste.playCounts[candidate.videoId] ?: 0
        score += min(ln1p(plays.toDouble()) * 4.0, 12.0)
        if (candidate.videoId in taste.likedIds) score += 10.0
        // Novelty: a small bonus for tracks outside the known rotation.
        if (plays == 0 && candidate.videoId !in taste.trackScores) score += 4.0
        // Language: match rewards, identified mismatch penalizes, unknown
        // (romanized/global) is neutral rather than assumed English.
        val language = candidate.language
        if (language != null) {
            score += when {
                language == taste.primaryLanguage -> 15.0
                language in taste.allowedLanguages -> 8.0
                taste.allowedLanguages.isNotEmpty() -> -12.0
                else -> 0.0
            }
            score += min((taste.languageScores[language] ?: 0.0).coerceAtLeast(0.0), 8.0)
        }
        // Recency for releases.
        candidate.releaseYear?.let { year ->
            score += when {
                year >= currentYear -> 8.0
                year == currentYear - 1 -> 5.0
                year >= currentYear - 3 -> 2.0
                else -> 0.0
            }
        }
        if (candidate.lossless) score += 3.0
        if (candidate.isVideo) score -= 10.0
        return score
    }

    /** Ranked candidates, excluded ones removed, stable for equal scores. */
    fun rank(
        candidates: List<Candidate>,
        taste: TasteSnapshot,
        currentYear: Int,
        limit: Int = Int.MAX_VALUE,
    ): List<Candidate> = candidates
        .mapIndexedNotNull { index, candidate ->
            score(candidate, taste, currentYear)?.let { Triple(candidate, it, index) }
        }
        .sortedWith(compareByDescending<Triple<Candidate, Double, Int>> { it.second }
            .thenBy { it.third })
        .take(limit)
        .map { it.first }

    /** Album/release score: artist affinity + recency + language. */
    fun albumScore(
        artistKey: String,
        language: String?,
        releaseYear: Int?,
        sourceRank: Int,
        taste: TasteSnapshot,
        currentYear: Int,
    ): Double = score(
        Candidate(
            videoId = "",
            artistKey = artistKey,
            language = language,
            sourceRank = sourceRank,
            releaseYear = releaseYear,
        ),
        taste,
        currentYear,
    ) ?: 0.0
}
