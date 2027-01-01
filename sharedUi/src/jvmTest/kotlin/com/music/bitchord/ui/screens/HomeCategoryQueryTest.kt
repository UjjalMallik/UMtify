package com.music.bitchord.ui.screens

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HomeCategoryQueryTest {

    @Test
    fun everyMoodCategoryHasCuratedSongQueries() {
        val moods = HomeMusicCategory.entries.filter {
            it != HomeMusicCategory.ALL && it != HomeMusicCategory.PODCASTS
        }
        for (category in moods) {
            val phrases = MoodFilterRules.curatedPhrases(category)
            assertTrue(phrases.size >= 3, "${category.label} phrases: $phrases")
            assertTrue(phrases.all { it.contains("song") || it.contains("hits") })
        }
    }

    @Test
    fun sleepQueriesNameCalmRealSongs() {
        val waves = MoodFilterRules.queryWaves(
            HomeMusicCategory.SLEEP, "Bengali", listOf("Arijit Singh"),
        )
        assertEquals(2, waves.size)
        assertTrue(waves[0].any { it.contains("calm sleep piano songs") })
        assertTrue(waves.flatten().none { it == "Sleep music songs" })
        assertTrue(waves.all { it.size <= 3 })
    }

    @Test
    fun queryWavesAreBoundedAndDistinct() {
        for (category in HomeMusicCategory.entries) {
            val waves = MoodFilterRules.queryWaves(category, "Hindi", listOf("Pritam"))
            assertTrue(waves.size <= 2)
            assertTrue(waves.all { it.size <= 3 })
            assertEquals(waves.flatten().distinct(), waves.flatten())
        }
    }

    @Test
    fun emptyAndThinResultsAreNeverCacheable() {
        assertFalse(MoodFilterRules.isCacheableCategoryResult(0))
        assertFalse(MoodFilterRules.isCacheableCategoryResult(7))
        assertTrue(MoodFilterRules.isCacheableCategoryResult(8))
        assertTrue(MoodFilterRules.isCacheableCategoryResult(30))
    }

    @Test
    fun positiveHitsRankCategoryPurity() {
        assertTrue(
            MoodFilterRules.positiveHits(
                HomeMusicCategory.SLEEP, "Calm Piano Night", "Ambient Artist",
            ) >= 3,
        )
        assertEquals(
            0,
            MoodFilterRules.positiveHits(
                HomeMusicCategory.SLEEP, "Party Anthem", "DJ X",
            ),
        )
    }
}
