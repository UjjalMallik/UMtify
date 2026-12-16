package com.music.bitchord.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LanguageTrackFilterTest {

    @Test
    fun detectsRegionalScriptAndLatinCatalogues() {
        assertEquals(LanguageTrackFilter.BENGALI, LanguageTrackFilter.detectLanguage("আমি তোমায় ভালোবাসি"))
        assertEquals(LanguageTrackFilter.HINDI, LanguageTrackFilter.detectLanguage("Tum Hi Ho", "Arijit Singh"))
        assertEquals(LanguageTrackFilter.PUNJABI, LanguageTrackFilter.detectLanguage("Excuses", "AP Dhillon"))
        assertEquals(LanguageTrackFilter.ENGLISH, LanguageTrackFilter.detectLanguage("Believer", "Imagine Dragons"))
    }

    @Test
    fun romanizedRegionalTitlesAreNotEnglish() {
        assertEquals(LanguageTrackFilter.BENGALI, LanguageTrackFilter.detectLanguage("Elo Elo", "Habib Wahid"))
        assertEquals(LanguageTrackFilter.BENGALI, LanguageTrackFilter.detectLanguage("Bhalobasha", "Imran"))
        assertEquals(LanguageTrackFilter.PUNJABI, LanguageTrackFilter.detectLanguage("Patola", "Guru Randhawa"))
        assertEquals(LanguageTrackFilter.HINDI, LanguageTrackFilter.detectLanguage("Banjaara Mai Tera", "Mohammed Irfan"))
        assertEquals(LanguageTrackFilter.HINDI, LanguageTrackFilter.detectLanguage("Ishq", "Faheem Abdullah"))
    }

    @Test
    fun unattributedLatinIsUnknownNotEnglish() {
        assertNull(LanguageTrackFilter.detectLanguage("Zxqv Wobble", "Qzx Band"))
        // Unknown/global is allowed for any profile rather than guessed.
        assertTrue(
            LanguageTrackFilter.isAllowedFor(
                setOf(LanguageTrackFilter.BENGALI),
                "Zxqv Wobble",
                "Qzx Band",
            ),
        )
    }

    @Test
    fun aKnownLanguageProfileRejectsOtherLanguages() {
        assertTrue(
            LanguageTrackFilter.isAllowedFor(
                setOf(LanguageTrackFilter.BENGALI),
                "আমি তোমায় ভালোবাসি",
            ),
        )
        assertFalse(
            LanguageTrackFilter.isAllowedFor(
                setOf(LanguageTrackFilter.BENGALI),
                "Believer",
                "Imagine Dragons",
            ),
        )
        assertFalse(
            LanguageTrackFilter.isAllowedFor(
                setOf(LanguageTrackFilter.PUNJABI),
                "Tum Hi Ho",
                "Arijit Singh",
            ),
        )
    }
}
