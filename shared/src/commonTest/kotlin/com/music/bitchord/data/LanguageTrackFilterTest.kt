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

    @Test
    fun namedLanguageMixMembershipIsStrict() {
        // Reported leaks: Bangla seed on English Mix, Bangla cover
        // on Hindi Mix, unattributed romanized rows claimed English.
        assertFalse(LanguageTrackFilter.matchesLanguage("English", "Aamar Gaan", "Bhoomi"))
        assertFalse(LanguageTrackFilter.matchesLanguage("English", "Monpura", "Unknown"))
        assertFalse(LanguageTrackFilter.matchesLanguage("Hindi", "Monpura", "Unknown"))
        assertFalse(LanguageTrackFilter.matchesLanguage("Hindi", "Aamar Gaan", "Bhoomi"))
        assertFalse(LanguageTrackFilter.matchesLanguage("English", "Tum Hi Ho", "Arijit Singh"))
        assertTrue(LanguageTrackFilter.matchesLanguage("English", "When You Believe", "Whitney Houston"))
        assertTrue(LanguageTrackFilter.matchesLanguage("English", "Believer", "Imagine Dragons"))
        assertTrue(LanguageTrackFilter.matchesLanguage("Hindi", "Tum Hi Ho", "Arijit Singh"))
        assertTrue(LanguageTrackFilter.matchesLanguage("Bengali", "Aamar Gaan", "Bhoomi"))
        assertTrue(LanguageTrackFilter.matchesLanguage("Bengali", "আমি তোমায় ভালোবাসি"))
    }

    @Test
    fun unattributedLatinJoinsOnlyOnSearchProvenance() {
        assertFalse(LanguageTrackFilter.matchesLanguage("Hindi", "Kesariya", "Unknown"))
        assertTrue(
            LanguageTrackFilter.matchesLanguage(
                "Hindi", "Kesariya", "Unknown",
                allowUnattributedLatin = true,
            ),
        )
        // English never takes unattributed rows, provenance or not:
        // every regional catalogue is romanized Latin.
        assertFalse(
            LanguageTrackFilter.matchesLanguage(
                "English", "Kesariya", "Unknown",
                allowUnattributedLatin = true,
            ),
        )
        // Positively other-language never joins on provenance.
        assertFalse(
            LanguageTrackFilter.matchesLanguage(
                "Hindi", "Aamar Gaan", "Bhoomi",
                allowUnattributedLatin = true,
            ),
        )
    }
}
