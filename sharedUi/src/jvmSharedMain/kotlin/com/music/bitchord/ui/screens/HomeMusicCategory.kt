package com.music.bitchord.ui.screens

/**
 * Curated mood & vibe categories displayed as a personalized, auto-ranked
 * horizontal chip strip at the top of the Home screen.
 */
enum class HomeMusicCategory(
    val id: String,
    val label: String,
    val subtitle: String,
) {
    ALL("all", "All", "Everything tailored for you"),
    SAD("sad", "Sad", "Heartbreak, Dard, Melancholy & Emotional Ballads"),
    ROMANCE("romance", "Romance", "Love Ballads, Soulful Duets & Ishq"),
    FEEL_GOOD("feel_good", "Feel good", "Sunny Day Vibes, Uplifting & Happy"),
    CHILL("chill", "Chill", "Lo-Fi, Acoustic, Relax & Unplugged"),
    PARTY("party", "Party", "Club Anthems, Dancefloor & High-Energy Beats"),
    WORKOUT("workout", "Workout", "Gym, Power Training & High Intensity"),
    ENERGIZE("energize", "Energize", "High Voltage, Motivation & Pump-Up"),
    FOCUS("focus", "Focus", "Deep Study, Instrumental & Concentration"),
    COMMUTE("commute", "Commute", "Roadtrips, Driving & On The Move"),
    SLEEP("sleep", "Sleep", "Ambient, Calm & Peaceful Night"),
    LATE_NIGHT("late_night", "Late Night", "Midnight Vibes, Atmospheric & Slowed"),
    PODCASTS("podcasts", "Podcasts", "Talks, Stories & Audio Shows"),
}

/**
 * Strict positive & negative mood guardrails and auto-ranking logic for
 * [HomeMusicCategory]. Ensures e.g. `Sad` NEVER includes happy, party, or
 * dance tracks.
 */
object MoodFilterRules {

    private val sadPositive = listOf(
        "sad", "dard", "judai", "tanhai", "bewafa", "heartbreak", "broken",
        "tears", "alone", "miss you", "yaad", "alvida", "biraha", "dukho",
        "kanna", "emotional", "unplugged sad", "lo-fi sad", "pain", "sorry",
        "khamoshi", "dil toota", "aansu", "rona", "virah", "melancholy",
    )

    private val sadNegative = listOf(
        "party", "dance", "club", "dj", "remix", "item", "bhangra", "nach",
        "happy", "joy", "celebration", "wedding", "shaadi", "mehndi", "holi",
        "workout", "gym", "pump", "energetic", "energize", "feel good", "disco",
        "swag", "anthem", "twerk", "garba", "navratri", "mashup", "upbeat",
    )

    private val romancePositive = listOf(
        "love", "ishq", "pyaar", "pyar", "romantic", "romance", "duet",
        "valentine", "mohabbat", "dil", "jaan", "sanam", "tere", "tum hi",
        "bhalobasha", "prem", "mon", "humsafar", "mashooq", "darling",
    )

    private val romanceNegative = listOf(
        "bewafa", "heartbreak", "judai", "workout", "gym", "dj", "remix",
        "twerk", "metal", "scream",
    )

    private val feelGoodPositive = listOf(
        "happy", "sunshine", "good vibes", "uplifting", "smile", "feel good",
        "joy", "bright", "cheerful", "summer", "morning", "breeze", "khushi",
    )

    private val feelGoodNegative = listOf(
        "sad", "dard", "heartbreak", "bewafa", "tears", "broken", "dukho",
        "kanna", "alvida", "alone", "pain",
    )

    private val chillPositive = listOf(
        "lofi", "lo-fi", "acoustic", "unplugged", "chill", "relax", "vibe",
        "easy", "soft", "bossa", "indie", "soulful", "gentle",
    )

    private val chillNegative = listOf(
        "workout", "gym", "hardstyle", "metal", "scream", "party", "dj",
        "club", "bhangra", "twerk",
    )

    private val partyPositive = listOf(
        "party", "dance", "club", "dj", "remix", "bhangra", "nach", "disco",
        "anthem", "floor", "bass", "edm", "swag", "holi", "shaadi", "garba",
    )

    private val partyNegative = listOf(
        "sad", "dard", "bewafa", "sleep", "lullaby", "ambient", "meditation",
        "dukho", "kanna", "tears",
    )

    private val workoutPositive = listOf(
        "workout", "gym", "pump", "power", "training", "beast", "run",
        "cardio", "hiit", "grind", "hustle", "motivation", "intense",
    )

    private val workoutNegative = listOf(
        "sad", "dard", "sleep", "lullaby", "ambient", "meditation", "slowed",
        "tears", "bewafa",
    )

    private val energizePositive = listOf(
        "energize", "energetic", "high voltage", "motivation", "pump", "boost",
        "upbeat", "power", "anthem", "rock", "electro", "fire",
    )

    private val energizeNegative = listOf(
        "sad", "dard", "sleep", "lullaby", "ambient", "meditation", "dukho",
    )

    private val focusPositive = listOf(
        "focus", "study", "instrumental", "concentration", "piano", "classical",
        "deep", "coding", "work", "reading", "ambient", "minimal",
    )

    private val focusNegative = listOf(
        "party", "dj", "club", "workout", "scream", "metal", "bhangra", "item",
    )

    private val commutePositive = listOf(
        "commute", "roadtrip", "road trip", "driving", "drive", "highway",
        "travel", "car", "cruising", "on the move", "journey", "safar",
    )

    private val commuteNegative = listOf(
        "sleep", "lullaby", "meditation",
    )

    private val sleepPositive = listOf(
        "sleep", "ambient", "calm", "peaceful", "night", "rain", "lullaby",
        "meditation", "dream", "soft", "white noise", "piano",
    )

    private val sleepNegative = listOf(
        "party", "dj", "club", "workout", "gym", "scream", "metal", "bhangra",
        "remix", "dance",
    )

    private val lateNightPositive = listOf(
        "late night", "midnight", "slowed", "reverb", "atmospheric", "night",
        "after hours", "lofi", "lo-fi", "soulful", "moonlight", "raat",
    )

    private val lateNightNegative = listOf(
        "workout", "gym", "bhangra", "garba", "holi", "children",
    )

    private val bengaliDesiPositive = listOf(
        "bengali", "bangla", "rabindra", "nazrul", "coke studio", "kolkata",
        "dhaka", "desi", "arijit", "anupam", "fossils", "shreya", "pritam",
        "atif", "mon", "bhalobasha", "tumi", "ami", "ekla", "basanta",
    )

    private val podcastsPositive = listOf(
        "podcast", "episode", "story", "talk", "interview", "audiobook",
        "show", "discussion", "chronicle",
    )

    fun positiveKeywords(category: HomeMusicCategory): List<String> = when (category) {
        HomeMusicCategory.ALL -> emptyList()
        HomeMusicCategory.SAD -> sadPositive
        HomeMusicCategory.ROMANCE -> romancePositive
        HomeMusicCategory.FEEL_GOOD -> feelGoodPositive
        HomeMusicCategory.CHILL -> chillPositive
        HomeMusicCategory.PARTY -> partyPositive
        HomeMusicCategory.WORKOUT -> workoutPositive
        HomeMusicCategory.ENERGIZE -> energizePositive
        HomeMusicCategory.FOCUS -> focusPositive
        HomeMusicCategory.COMMUTE -> commutePositive
        HomeMusicCategory.SLEEP -> sleepPositive
        HomeMusicCategory.LATE_NIGHT -> lateNightPositive
        HomeMusicCategory.PODCASTS -> podcastsPositive
    }

    fun negativeKeywords(category: HomeMusicCategory): List<String> = when (category) {
        HomeMusicCategory.ALL -> emptyList()
        HomeMusicCategory.SAD -> sadNegative
        HomeMusicCategory.ROMANCE -> romanceNegative
        HomeMusicCategory.FEEL_GOOD -> feelGoodNegative
        HomeMusicCategory.CHILL -> chillNegative
        HomeMusicCategory.PARTY -> partyNegative
        HomeMusicCategory.WORKOUT -> workoutNegative
        HomeMusicCategory.ENERGIZE -> energizeNegative
        HomeMusicCategory.FOCUS -> focusNegative
        HomeMusicCategory.COMMUTE -> commuteNegative
        HomeMusicCategory.SLEEP -> sleepNegative
        HomeMusicCategory.LATE_NIGHT -> lateNightNegative
        HomeMusicCategory.PODCASTS -> emptyList()
    }

    /**
     * Strict check for local/liked/history items: must NOT contain any negative
     * keyword and MUST contain at least one positive keyword.
     */
    fun matches(
        category: HomeMusicCategory,
        title: String,
        artist: String,
        album: String? = null,
    ): Boolean {
        if (category == HomeMusicCategory.ALL) return true
        val text = buildSearchText(title, artist, album)
        if (negativeKeywords(category).any { text.contains(it) }) return false
        return positiveKeywords(category).any { text.contains(it) }
    }

    /**
     * Guardrail for online search results already queried with mood terms:
     * strictly excludes any negative keyword (e.g. happy/party/remix in Sad).
     */
    fun passesNegativeGuardrail(
        category: HomeMusicCategory,
        title: String,
        artist: String,
        album: String? = null,
    ): Boolean {
        if (category == HomeMusicCategory.ALL) return true
        val text = buildSearchText(title, artist, album)
        return negativeKeywords(category).none { text.contains(it) }
    }

    private fun buildSearchText(title: String, artist: String, album: String?): String =
        buildString(title.length + artist.length + (album?.length ?: 0) + 4) {
            append(title.lowercase())
            append(' ')
            append(artist.lowercase())
            if (!album.isNullOrBlank()) {
                append(' ')
                append(album.lowercase())
            }
        }

    /**
     * Curated search phrases per category, best first. A generic
     * "<label> music songs" query defined Sleep/Focus/Commute before and
     * returned long ambient videos or nothing the song filter kept, so
     * those chips stood empty. Every phrase names real songs.
     */
    fun curatedPhrases(category: HomeMusicCategory): List<String> = when (category) {
        HomeMusicCategory.ALL -> emptyList()
        HomeMusicCategory.SAD -> listOf(
            "best sad songs", "sad heartbreak emotional songs", "sad melody songs",
        )
        HomeMusicCategory.ROMANCE -> listOf(
            "best romantic love songs", "romantic melody songs", "love duet songs",
        )
        HomeMusicCategory.FEEL_GOOD -> listOf(
            "happy feel good songs", "uplifting sunny songs", "cheerful hits songs",
        )
        HomeMusicCategory.CHILL -> listOf(
            "chill lofi acoustic songs", "relaxing unplugged songs", "soft chill songs",
        )
        HomeMusicCategory.PARTY -> listOf(
            "best party dance hits", "club dance songs", "party anthem songs",
        )
        HomeMusicCategory.WORKOUT -> listOf(
            "workout gym motivation songs", "high energy training songs", "pump up songs",
        )
        HomeMusicCategory.ENERGIZE -> listOf(
            "energetic upbeat hits", "motivation power songs", "high voltage songs",
        )
        HomeMusicCategory.FOCUS -> listOf(
            "instrumental focus piano songs", "study concentration music songs",
            "calm instrumental songs",
        )
        HomeMusicCategory.COMMUTE -> listOf(
            "road trip driving songs", "travel journey songs", "highway drive hits",
        )
        HomeMusicCategory.SLEEP -> listOf(
            "calm sleep piano songs", "peaceful night lullaby songs",
            "soft ambient sleep songs", "relaxing night melody songs",
        )
        HomeMusicCategory.LATE_NIGHT -> listOf(
            "late night slowed reverb songs", "midnight lofi songs",
            "atmospheric night songs",
        )
        HomeMusicCategory.PODCASTS -> listOf("best podcast episodes")
    }

    /**
     * Two bounded query waves: wave 1 is taste + language + best curated,
     * wave 2 only runs when wave 1 came back thin, widening with the
     * remaining curated phrases. Never more than three searches a wave,
     * so a chip tap is not a fan-out storm.
     */
    fun queryWaves(
        category: HomeMusicCategory,
        languageLabel: String?,
        topArtists: List<String>,
    ): List<List<String>> {
        val phrases = curatedPhrases(category)
        if (phrases.isEmpty()) return emptyList()
        val first = phrases.first()
        val wave1 = buildList {
            languageLabel?.takeIf { it.isNotBlank() }?.let { add("$it $first") }
            add(first)
            topArtists.firstOrNull()?.takeIf { it.isNotBlank() }
                ?.let { add("$it $first") }
        }.distinct().take(3)
        val wave2 = buildList {
            phrases.drop(1).forEach { phrase ->
                languageLabel?.takeIf { it.isNotBlank() }?.let { add("$it $phrase") }
                add(phrase)
            }
        }.distinct().filter { it !in wave1 }.take(3)
        return listOf(wave1, wave2).filter { it.isNotEmpty() }
    }

    /** Positive-keyword hits, for ranking online rows by category purity. */
    fun positiveHits(category: HomeMusicCategory, title: String, artist: String): Int {
        val text = buildSearchText(title, artist, null)
        return positiveKeywords(category).count { text.contains(it) }
    }

    /** A result set worth caching; empty/thin sets must retry next tap. */
    fun isCacheableCategoryResult(count: Int): Boolean = count >= 8

    /**
     * Automatically ranks all categories so the user's preferred moods appear
     * right up front (positions 1, 2, 3, ...), while keeping [HomeMusicCategory.ALL]
     * pinned at index 0.
     */
    fun rankCategories(
        affinityScores: Map<String, Int>,
        recentAndLikedTexts: List<String>,
        currentHour: Int,
    ): List<HomeMusicCategory> {
        val others = HomeMusicCategory.entries.filter { it != HomeMusicCategory.ALL }
        val scored = others.map { category ->
            var score = (affinityScores[category.id] ?: 0) * 10
            val pos = positiveKeywords(category)
            if (pos.isNotEmpty() && recentAndLikedTexts.isNotEmpty()) {
                var historyHits = 0
                for (text in recentAndLikedTexts) {
                    val lower = text.lowercase()
                    if (pos.any { lower.contains(it) }) {
                        historyHits++
                    }
                }
                score += historyHits * 3
            }
            // Gentle time-of-day boost
            score += when (category) {
                HomeMusicCategory.LATE_NIGHT -> if (currentHour >= 22 || currentHour < 5) 6 else 0
                HomeMusicCategory.SLEEP -> if (currentHour >= 22 || currentHour < 5) 5 else 0
                HomeMusicCategory.ENERGIZE -> if (currentHour in 6..10) 4 else 0
                HomeMusicCategory.COMMUTE -> if (currentHour in 6..10) 4 else 0
                HomeMusicCategory.FOCUS -> if (currentHour in 11..16) 3 else 0
                HomeMusicCategory.FEEL_GOOD -> if (currentHour in 11..16) 3 else 0
                HomeMusicCategory.CHILL -> if (currentHour in 17..21) 3 else 0
                HomeMusicCategory.PARTY -> if (currentHour in 17..21) 3 else 0
                else -> 0
            }
            category to score
        }
        val sorted = scored.sortedWith(
            compareByDescending<Pair<HomeMusicCategory, Int>> { it.second }
                .thenBy { it.first.ordinal },
        ).map { it.first }
        return listOf(HomeMusicCategory.ALL) + sorted
    }
}
