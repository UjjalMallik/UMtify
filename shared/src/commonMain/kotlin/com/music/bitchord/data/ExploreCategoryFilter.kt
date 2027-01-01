package com.music.bitchord.data

import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.ShelfItem

/**
 * Purity gate for Explore category cards (Bengali, Folk & acoustic,
 * Classical, Country & Americana, every mood/genre/language card).
 *
 * A card is a promise: everything behind it — shelves, queue, cover —
 * must match the label. Membership is decided from the only evidence a
 * catalogue row carries: title/subtitle text (script, language and
 * genre keywords, known acts) plus provenance (the row came from that
 * category's own YouTube Music page or a category-specific search).
 *
 * The rule mirrors [LanguageTrackFilter.matchesLanguage]: a positive
 * signal for the category keeps a row, an explicit mismatched signal
 * (another industry/genre named in the row, or a positively detected
 * other language on a western-genre card) drops it even on provenance,
 * and an unattributed row joins only on provenance. Nothing is ever
 * backfilled with a mismatched track to make a card look full; a thin
 * card shows fewer songs.
 *
 * Moods (Chill, Party, Sleep, …) cannot be positively classified from
 * a title/artist pair, so they are provenance-trusted with hard
 * negatives only (a Sleep card never keeps a club/DJ row). Charts are
 * a popularity promise, not a genre one, and are provenance-trusted.
 */
object ExploreCategoryFilter {

    enum class Kind { MOOD, GENRE, LANGUAGE, CHARTS, UNKNOWN }

    private val MOOD_TITLES = setOf(
        "chill", "commute", "energize", "energy", "feel good", "focus",
        "gaming", "party", "romance", "sad", "sleep", "workout",
        "happy", "relax", "relaxing", "study", "driving", "road trip",
        "dinner", "morning", "night", "late night", "mood",
    )

    /** Category title -> language key understood by [matches]. */
    private val LANGUAGE_TITLES = mapOf(
        "bengali" to "bengali",
        "bangla" to "bengali",
        "hindi" to "hindi",
        "bollywood" to "hindi",
        "punjabi" to "punjabi",
        "tamil" to "tamil",
        "telugu" to "telugu",
        "kannada" to "kannada",
        "malayalam" to "malayalam",
        "marathi" to "marathi",
        "gujarati" to "gujarati",
        "odia" to "odia",
        "bhojpuri" to "bhojpuri",
        "urdu" to "urdu",
        "arabic" to "arabic",
        "k-pop" to "korean",
        "kpop" to "korean",
        "korean" to "korean",
    )

    /**
     * Which Explore chip leg a card belongs to. Language cards ride the
     * Genres leg (that is where YouTube Music files Bengali/Hindi);
     * an unrecognised card falls back to its section title, and if that
     * says nothing either it stays on All Vibes only rather than being
     * misfiled under a chip it may not belong to.
     */
    fun kindOf(categoryTitle: String, sectionTitle: String? = null): Kind {
        val title = categoryTitle.trim().lowercase()
        when {
            title in MOOD_TITLES -> return Kind.MOOD
            title in LANGUAGE_TITLES -> return Kind.LANGUAGE
            genreKey(title) != null -> return Kind.GENRE
            title.contains("chart") || title.contains("trending") ||
                title.contains("top hits") -> return Kind.CHARTS
        }
        val section = sectionTitle?.trim()?.lowercase().orEmpty()
        return when {
            section.contains("mood") || section.contains("moment") -> Kind.MOOD
            section.contains("genre") -> Kind.GENRE
            section.contains("chart") || section.contains("trend") -> Kind.CHARTS
            else -> Kind.UNKNOWN
        }
    }

    /** Canonical genre key for a category title, or null. */
    private fun genreKey(title: String): String? = when {
        title.contains("carnatic") -> "carnatic"
        title.contains("hindustani") -> "hindustani"
        title.contains("classical") -> "classical"
        title.contains("folk") -> "folk"
        title.contains("country") || title.contains("americana") -> "country"
        title.contains("jazz") -> "jazz"
        title.contains("metal") -> "metal"
        title.contains("hip-hop") || title.contains("hip hop") ||
            title == "rap" -> "hiphop"
        title.contains("electronic") -> "electronic"
        title.contains("dance") -> "dance"
        title.contains("indie") -> "indie"
        title.contains("r&b") || title.contains("rhythm and blues") -> "rnb"
        title.contains("rock") -> "rock"
        title.contains("latin") -> "latin"
        title.contains("african") || title.contains("afrobeats") -> "african"
        title == "pop" || title.contains("pop music") -> "pop"
        else -> null
    }

    /**
     * Whether one row (song, playlist or album card) belongs behind
     * [categoryTitle]. [provenance] is true when the row came from the
     * category's own browse page or a category-specific search query.
     */
    fun matches(
        categoryTitle: String,
        title: String,
        subtitle: String? = null,
        provenance: Boolean = false,
    ): Boolean {
        val category = categoryTitle.trim().lowercase()
        LANGUAGE_TITLES[category]?.let { language ->
            return matchesLanguageCategory(language, title, subtitle, provenance)
        }
        genreKey(category)?.let { genre ->
            return matchesGenre(genre, title, subtitle, provenance)
        }
        return when (kindOf(categoryTitle)) {
            Kind.MOOD -> matchesMood(category, title, subtitle, provenance)
            // Charts promise popularity, not a sound; an unknown new
            // category is trusted on provenance rather than blanked.
            Kind.CHARTS, Kind.UNKNOWN -> provenance ||
                hasAny(title, subtitle, listOf("chart", "trending", "top hits", "top songs"))
            Kind.GENRE, Kind.LANGUAGE -> provenance
        }
    }

    /**
     * Category shelves with mismatched rows removed and empty shelves
     * dropped. A shelf whose own title names a mismatched industry or
     * genre ("Bollywood Instrumentals" inside Classical) is dropped
     * whole, however its rows read individually.
     */
    fun filterShelves(
        categoryTitle: String,
        shelves: List<HomeShelf>,
        provenance: Boolean = true,
    ): List<HomeShelf> = shelves.mapNotNull { shelf ->
        if (shelfTitleMismatches(categoryTitle, shelf.title)) return@mapNotNull null
        val items = shelf.items.filter {
            matches(categoryTitle, it.title, it.subtitle, provenance)
        }
        if (items.isEmpty()) null else shelf.copy(items = items)
    }

    /**
     * The card cover: the first thumbnail belonging to a row that
     * actually matches the category, or null (gradient sleeve) rather
     * than a mismatched cover.
     */
    fun coverUrl(categoryTitle: String, shelves: List<HomeShelf>): String? =
        filterShelves(categoryTitle, shelves)
            .asSequence()
            .flatMap { it.items.asSequence() }
            .mapNotNull(ShelfItem::thumbnailUrl)
            .firstOrNull { it.isNotBlank() }

    /**
     * Widening searches for a thin category page, in order. Every query
     * stays inside the category; the caller stops as soon as enough
     * matching rows have landed and never fills from outside.
     */
    fun fallbackSongQueries(categoryTitle: String): List<String> {
        val category = categoryTitle.trim().lowercase()
        LANGUAGE_TITLES[category]?.let { language ->
            return when (language) {
                "bengali" -> listOf("বাংলা গান Bangla songs", "Bangla hit songs")
                "hindi" -> listOf("Bollywood Hindi hit songs", "Hindi songs")
                "arabic" -> listOf("Arabic songs", "Arabic hits playlist songs")
                "korean" -> listOf("K-Pop songs", "Korean pop hits")
                else -> listOf("${LanguageTrackFilter.labelFor(language)} songs")
            }
        }
        return when (genreKey(category)) {
            "classical" -> listOf(
                "classical music symphony concerto",
                "classical piano violin masterpieces",
            )
            "carnatic" -> listOf("Carnatic classical raga", "Carnatic vocal kriti")
            "hindustani" -> listOf("Hindustani classical raga sitar", "khayal thumri classical")
            "folk" -> listOf("folk acoustic songs", "acoustic folk unplugged songs")
            "country" -> listOf("country americana songs", "classic country hits")
            "jazz" -> listOf("jazz saxophone standards", "smooth jazz songs")
            "metal" -> listOf("heavy metal songs", "metal classics")
            "hiphop" -> listOf("hip hop rap songs", "rap hits")
            "electronic" -> listOf("electronic edm house music", "edm hits")
            "dance" -> listOf("dance club hits", "disco dance classics")
            "indie" -> listOf("indie alternative songs", "indie folk pop songs")
            "rnb" -> listOf("r&b soul songs", "neo soul rnb hits")
            "rock" -> listOf("classic rock songs", "alternative rock hits")
            "pop" -> listOf("pop hits songs", "top pop songs")
            "latin" -> listOf("latin reggaeton songs", "latin pop salsa hits")
            "african" -> listOf("afrobeats songs", "amapiano afro pop hits")
            else -> listOf("$categoryTitle songs", "$categoryTitle hits")
        }
    }

    // ---- language categories -------------------------------------------

    private val ARABIC_SCRIPT = Regex("[\\u0600-\\u06FF]")
    private val HANGUL_SCRIPT = Regex("[\\uAC00-\\uD7AF]")

    private val ARABIC_SIGNALS = listOf(
        "arabic", "amr diab", "nancy ajram", "elissa", "tamer hosny",
        "mohamed ramadan", "haifa wehbe", "assala", "kadim al sahir",
        "sherine", "angham", "majid al mohandis", "hussein al jassmi",
        "ahmed saad", "mahraganat", "shaabi", "ragheb alama", "wael kfoury",
        "kazem al saher", "fairuz", "umm kulthum", "mohammed abdu",
    )

    private val KOREAN_SIGNALS = listOf(
        "k-pop", "kpop", "korean", "bts", "blackpink", "twice", "exo",
        "stray kids", "seventeen", "newjeans", "aespa", "le sserafim",
        "jungkook", "jimin", "taehyung", "j-hope", "suga",
        "red velvet", "itzy", "enhypen", "ateez", "gidle", "g idle",
        "mamamoo", "psy", "gangnam", "taeyeon", "baekhyun",
    )

    private fun matchesLanguageCategory(
        language: String,
        title: String,
        subtitle: String?,
        provenance: Boolean,
    ): Boolean {
        val raw = "$title ${subtitle.orEmpty()}"
        return when (language) {
            "arabic" -> when {
                ARABIC_SCRIPT.containsMatchIn(raw) -> true
                hasAny(title, subtitle, ARABIC_SIGNALS) -> true
                // A row positively read as another language never joins
                // on provenance; an unattributed one may.
                LanguageTrackFilter.detectLanguage(title, subtitle) != null -> false
                else -> provenance
            }
            "korean" -> when {
                HANGUL_SCRIPT.containsMatchIn(raw) -> true
                hasAny(title, subtitle, KOREAN_SIGNALS) -> true
                LanguageTrackFilter.detectLanguage(title, subtitle) != null -> false
                else -> provenance
            }
            // Bengali stays strict inside matchesLanguage (script or a
            // Bengali marker); Hindi and friends take unattributed rows
            // only on provenance and never a positively other-language
            // row — the old isHindi default-true leak is closed here.
            else -> LanguageTrackFilter.matchesLanguage(
                language, title, null, subtitle,
                allowUnattributedLatin = provenance,
            )
        }
    }

    // ---- genre categories ----------------------------------------------

    private class GenreSignals(
        val positive: List<String>,
        val hardNegative: List<String>,
        /** A positively detected regional language disqualifies the row. */
        val regionalLanguageIsMismatch: Boolean = true,
        /**
         * A positively detected English row (known pop act / English
         * title words) with no genre signal of its own disqualifies
         * the row: an Ed Sheeran track does not belong on Metal, Jazz
         * or Folk cards just because the category page served it.
         * Pop is the exception; English pop is its home catalogue.
         */
        val englishLanguageIsMismatch: Boolean = true,
    )

    private val REGIONAL_INDUSTRIES = listOf(
        "bollywood", "bangla", "bengali", "kollywood", "tollywood",
        "bhojpuri", "haryanvi", "marathi", "tamil", "telugu", "kannada",
        "malayalam", "punjabi",
    )

    private val GENRE_SIGNALS: Map<String, GenreSignals> = mapOf(
        "classical" to GenreSignals(
            positive = listOf(
                "classical", "symphony", "concerto", "sonata", "quartet",
                "orchestra", "philharmonic", "opera", "aria", "nocturne",
                "etude", "prelude", "fugue", "requiem", "overture",
                "beethoven", "mozart", "bach", "chopin", "tchaikovsky",
                "vivaldi", "debussy", "schubert", "brahms", "handel",
                "liszt", "rachmaninoff", "mendelssohn", "schumann", "haydn",
                "verdi", "puccini", "wagner", "mahler", "dvorak", "grieg",
                "sibelius", "violin", "cello", "piano sonata",
            ),
            hardNegative = REGIONAL_INDUSTRIES + listOf(
                "remix", "dj", "lofi", "lo fi", "hip hop", "rap", "edm",
                "club", "trap", "k-pop", "reggaeton", "country",
            ),
        ),
        "carnatic" to GenreSignals(
            positive = listOf(
                "carnatic", "raga", "ragam", "kriti", "veena", "mridangam",
                "thyagaraja", "subbulakshmi", "semmangudi", "ariyakudi",
                "south indian classical",
            ),
            hardNegative = listOf(
                "bollywood", "bangla", "bengali", "hindustani", "remix",
                "dj", "hip hop", "rap", "edm",
            ),
            regionalLanguageIsMismatch = false,
        ),
        "hindustani" to GenreSignals(
            positive = listOf(
                "hindustani", "khayal", "raga", "sitar", "sarod", "tabla",
                "bansuri", "shehnai", "ravi shankar", "ali akbar",
                "vilayat khan", "bismillah khan", "kishori amonkar",
                "bhimsen joshi", "ustad", "thumri", "dhrupad",
                "north indian classical",
            ),
            hardNegative = listOf(
                "bollywood", "bangla", "bengali", "carnatic", "remix",
                "dj", "hip hop", "rap", "edm",
            ),
            regionalLanguageIsMismatch = false,
        ),
        "folk" to GenreSignals(
            positive = listOf(
                "folk", "acoustic", "unplugged", "baul", "lalon",
                "bhatiali", "bhawaiya", "jhumur", "lokgeet", "lok geet",
                "bob dylan", "joan baez", "simon and garfunkel", "mumford",
                "lumineers", "fleet foxes", "bon iver", "hozier",
                "vance joy", "singer songwriter", "banjo", "mandolin",
                "harmonica", "bluegrass", "americana", "indie folk",
                "folk rock",
            ),
            hardNegative = listOf(
                "bollywood", "remix", "dj", "club", "edm", "trap",
                "hip hop", "rap", "metal", "k-pop", "reggaeton",
            ),
            // Folk is local everywhere: a Bangla/Hindi folk row belongs
            // here, so a detected regional language is not a mismatch.
            regionalLanguageIsMismatch = false,
        ),
        "country" to GenreSignals(
            positive = listOf(
                "country", "americana", "nashville", "honky tonk",
                "bluegrass", "johnny cash", "dolly parton", "willie nelson",
                "luke combs", "morgan wallen", "zach bryan",
                "chris stapleton", "blake shelton", "carrie underwood",
                "keith urban", "alan jackson", "george strait",
                "garth brooks", "shania twain", "kenny rogers",
                "hank williams", "merle haggard", "kacey musgraves",
                "tyler childers", "colter wall", "sturgill simpson",
                "jason aldean", "luke bryan", "florida georgia line",
                "maren morris",
            ),
            hardNegative = REGIONAL_INDUSTRIES + listOf(
                "remix", "dj", "hip hop", "rap", "trap", "k-pop",
                "reggaeton", "latin", "edm", "metal", "jazz", "classical",
            ),
        ),
        "jazz" to GenreSignals(
            positive = listOf(
                "jazz", "saxophone", "bebop", "bossa nova", "miles davis",
                "john coltrane", "louis armstrong", "ella fitzgerald",
                "duke ellington", "charlie parker", "thelonious",
                "bill evans", "chet baker", "nina simone", "billie holiday",
                "norah jones", "diana krall", "kamasi", "smooth jazz",
                "jazz piano",
            ),
            hardNegative = REGIONAL_INDUSTRIES + listOf(
                "remix", "dj", "hip hop", "rap", "trap", "edm", "metal",
                "country", "k-pop", "reggaeton",
            ),
        ),
        "metal" to GenreSignals(
            positive = listOf(
                "metal", "metallica", "iron maiden", "black sabbath",
                "slipknot", "avenged sevenfold", "pantera", "megadeth",
                "slayer", "judas priest", "motorhead", "rammstein",
                "system of a down", "disturbed", "korn", "deftones",
                "gojira", "mastodon", "opeth", "dream theater",
                "heavy metal", "thrash", "death metal", "metalcore",
                "nu metal", "doom metal", "black metal",
            ),
            hardNegative = REGIONAL_INDUSTRIES + listOf(
                "remix", "dj", "edm", "country", "jazz", "classical",
                "k-pop", "reggaeton", "folk",
            ),
        ),
        "hiphop" to GenreSignals(
            positive = listOf(
                "hip hop", "rap", "trap", "eminem", "drake", "kendrick",
                "j cole", "kanye", "jay z", "nas", "tupac", "2pac",
                "notorious", "snoop", "dr dre", "lil wayne", "nicki minaj",
                "cardi b", "megan thee stallion", "travis scott",
                "migos", "21 savage", "lil baby", "gunna", "young thug",
                "juice wrld", "xxxtentacion", "chance the rapper",
                "tyler the creator", "asap rocky", "playboi carti",
                "ice spice", "pop smoke", "honey singh", "badshah",
                "raftaar", "emiway", "mc stan", "krsna",
                "seedhe maut", "brodha v",
            ),
            hardNegative = listOf(
                "bangla", "bengali", "country", "classical", "jazz",
                "metal", "folk", "k-pop", "reggaeton", "latin",
            ),
        ),
        "electronic" to GenreSignals(
            positive = listOf(
                "electronic", "edm", "house music", "techno", "trance",
                "dubstep", "drum and bass", "electro", "synthwave",
                "future bass", "progressive house", "deep house",
                "tropical house", "alan walker", "marshmello", "avicii",
                "calvin harris", "david guetta", "martin garrix", "tiesto",
                "deadmau5", "skrillex", "diplo", "kygo", "zedd",
                "chainsmokers", "illenium", "madeon", "porter robinson",
                "flume", "disclosure", "daft punk", "aphex twin", "bonobo",
            ),
            hardNegative = REGIONAL_INDUSTRIES + listOf(
                "country", "jazz", "classical", "folk", "metal", "k-pop",
            ),
        ),
        "dance" to GenreSignals(
            positive = listOf(
                "dance hits", "dance mix", "dance playlist", "dance music",
                "dancefloor", "dance floor", "club anthems", "club hits",
                "disco", "edm", "house music", "techno", "eurodance",
                "dance pop", "calvin harris", "david guetta", "avicii",
                "dua lipa",
            ),
            hardNegative = REGIONAL_INDUSTRIES + listOf(
                "classical", "jazz", "country", "folk", "metal",
            ),
        ),
        "indie" to GenreSignals(
            positive = listOf(
                "indie", "alternative", "alt rock", "arctic monkeys",
                "the strokes", "vampire weekend", "tame impala", "bon iver",
                "fleet foxes", "phoebe bridgers", "clairo",
                "rex orange county", "boygenius", "the 1975",
                "glass animals", "cage the elephant", "foster the people",
                "mgmt", "alt j", "lorde", "florence and the machine",
                "lumineers", "mumford", "hozier", "vance joy",
                "shoegaze", "dream pop", "bedroom pop",
            ),
            hardNegative = REGIONAL_INDUSTRIES + listOf(
                "hip hop", "rap", "metal", "country", "jazz", "classical",
                "edm", "k-pop", "reggaeton",
            ),
        ),
        "rnb" to GenreSignals(
            positive = listOf(
                "r and b", "rnb", "rhythm and blues", "soul", "neo soul",
                "usher", "beyonce", "rihanna", "the weeknd", "frank ocean",
                "sza", "daniel caesar", "khalid", "alicia keys",
                "john legend", "mary j blige", "mariah carey",
                "whitney houston", "luther vandross", "stevie wonder",
                "marvin gaye", "aretha franklin", "amy winehouse",
                "jorja smith", "summer walker", "brent faiyaz", "giveon",
                "chris brown", "trey songz", "ne yo", "miguel",
                "jhene aiko", "kehlani",
            ),
            hardNegative = REGIONAL_INDUSTRIES + listOf(
                "country", "metal", "classical", "k-pop", "reggaeton",
            ),
        ),
        "rock" to GenreSignals(
            positive = listOf(
                "rock", "alternative rock", "classic rock", "led zeppelin",
                "pink floyd", "queen", "ac dc", "guns n roses", "nirvana",
                "pearl jam", "foo fighters", "red hot chili peppers",
                "green day", "blink 182", "linkin park", "radiohead",
                "muse", "rolling stones", "the beatles", "jimi hendrix",
                "eric clapton", "bon jovi", "aerosmith", "arctic monkeys",
                "the killers", "kings of leon", "oasis", "u2",
                "bruce springsteen", "tom petty", "fleetwood mac",
                "eagles", "deep purple",
            ),
            hardNegative = REGIONAL_INDUSTRIES + listOf(
                "hip hop", "rap", "edm", "country", "jazz", "classical",
                "k-pop", "reggaeton",
            ),
        ),
        "pop" to GenreSignals(
            positive = listOf(
                "pop hits", "pop music", "pop songs", "top 40",
                "taylor swift", "ed sheeran", "dua lipa", "ariana grande",
                "justin bieber", "billie eilish", "olivia rodrigo",
                "sabrina carpenter", "harry styles", "selena gomez",
                "shawn mendes", "camila cabello", "charlie puth",
                "sam smith", "adele", "katy perry", "lady gaga",
                "miley cyrus", "bruno mars", "the weeknd", "post malone",
                "imagine dragons", "maroon 5", "one direction",
            ),
            hardNegative = REGIONAL_INDUSTRIES + listOf(
                "metal", "jazz", "classical", "country", "rap", "k-pop",
                "pop smoke",
            ),
            englishLanguageIsMismatch = false,
        ),
        "latin" to GenreSignals(
            positive = listOf(
                "latin", "reggaeton", "salsa", "bachata", "merengue",
                "cumbia", "banda", "corridos", "regional mexican",
                "bad bunny", "j balvin", "karol g", "shakira",
                "daddy yankee", "maluma", "ozuna", "anuel", "rauw alejandro",
                "feid", "peso pluma", "enrique iglesias", "ricky martin",
                "luis fonsi", "despacito", "becky g", "natti natasha",
                "rosalia", "morat", "sebastian yatra", "manuel turizo",
                "myke towers", "arcangel", "don omar", "wisin", "yandel",
                "spanish",
            ),
            hardNegative = REGIONAL_INDUSTRIES + listOf(
                "k-pop", "country", "metal", "jazz", "classical",
            ),
        ),
        "african" to GenreSignals(
            positive = listOf(
                "african", "afrobeats", "afrobeat", "amapiano", "afro pop",
                "afropop", "burna boy", "wizkid", "davido", "tems",
                "ayra starr", "rema", "asake", "tyla", "ckay", "omah lay",
                "fireboy", "joeboy", "mr eazi", "yemi alade", "tiwa savage",
                "fela kuti", "angelique kidjo", "diamond platnumz",
                "harmonize", "kabza de small", "dj maphorisa", "focalistic",
                "uncle waffles",
            ),
            hardNegative = REGIONAL_INDUSTRIES + listOf(
                "latin", "reggaeton", "k-pop", "country", "metal",
                "classical", "jazz",
            ),
        ),
    )

    private val REGIONAL_LANGUAGE_KEYS = setOf(
        LanguageTrackFilter.BENGALI, LanguageTrackFilter.HINDI,
        LanguageTrackFilter.PUNJABI, LanguageTrackFilter.TAMIL,
        LanguageTrackFilter.TELUGU, LanguageTrackFilter.KANNADA,
        LanguageTrackFilter.MALAYALAM, LanguageTrackFilter.MARATHI,
        LanguageTrackFilter.BHOJPURI, LanguageTrackFilter.GUJARATI,
        LanguageTrackFilter.ODIA, LanguageTrackFilter.URDU,
    )

    private fun matchesGenre(
        genre: String,
        title: String,
        subtitle: String?,
        provenance: Boolean,
    ): Boolean {
        val signals = GENRE_SIGNALS[genre] ?: return provenance
        // An explicit mismatched label wins over a positive one:
        // "Bollywood Classical Piano" is not a Classical card row.
        if (hasAny(title, subtitle, signals.hardNegative)) return false
        if (hasAny(title, subtitle, signals.positive)) return true
        val detected = LanguageTrackFilter.detectLanguage(title, subtitle)
        if (signals.regionalLanguageIsMismatch &&
            detected != null && detected in REGIONAL_LANGUAGE_KEYS
        ) {
            return false
        }
        if (signals.englishLanguageIsMismatch &&
            detected == LanguageTrackFilter.ENGLISH
        ) {
            return false
        }
        return provenance
    }

    private fun shelfTitleMismatches(categoryTitle: String, shelfTitle: String): Boolean {
        val category = categoryTitle.trim().lowercase()
        val genre = genreKey(category) ?: return false
        val signals = GENRE_SIGNALS[genre] ?: return false
        return hasAny(shelfTitle, null, signals.hardNegative) &&
            !hasAny(shelfTitle, null, signals.positive)
    }

    // ---- mood categories -----------------------------------------------

    private val MOOD_HARD_NEGATIVES: Map<String, List<String>> = mapOf(
        "sleep" to listOf("party", "club", "dj", "remix", "workout", "gym", "dance hits"),
        "workout" to listOf("sleep", "lullaby", "meditation"),
        "energize" to listOf("sleep", "lullaby", "meditation"),
        "energy" to listOf("sleep", "lullaby", "meditation"),
        "sad" to listOf("party", "club", "dj", "workout"),
        "party" to listOf("sleep", "lullaby", "meditation"),
        "focus" to listOf("party", "club", "dj"),
        "chill" to listOf("workout", "gym", "metal"),
        "romance" to listOf("workout", "gym"),
        "gaming" to listOf("sleep", "lullaby"),
    )

    private fun matchesMood(
        category: String,
        title: String,
        subtitle: String?,
        provenance: Boolean,
    ): Boolean {
        val negatives = MOOD_HARD_NEGATIVES[category].orEmpty()
        if (negatives.isNotEmpty() && hasAny(title, subtitle, negatives)) return false
        return provenance || hasAny(title, subtitle, listOf(category))
    }

    // ---- text matching --------------------------------------------------

    /**
     * Word-boundary phrase matching on folded text: "rock" matches
     * "Classic Rock" but not "Rockabye", "r&b" and "R and B" fold to
     * the same tokens, and accents fold (Beyoncé == beyonce).
     */
    private fun hasAny(title: String, subtitle: String?, phrases: List<String>): Boolean {
        val text = normalize("$title ${subtitle.orEmpty()}")
        if (text.isBlank()) return false
        val padded = " $text "
        return phrases.any { phrase ->
            val needle = normalize(phrase)
            needle.isNotBlank() && padded.contains(" $needle ")
        }
    }

    private fun normalize(text: String): String {
        val folded = buildString(text.length) {
            for (char in text.lowercase()) {
                append(
                    when (char) {
                        'à', 'á', 'â', 'ã', 'ä', 'å' -> 'a'
                        'è', 'é', 'ê', 'ë' -> 'e'
                        'ì', 'í', 'î', 'ï' -> 'i'
                        'ò', 'ó', 'ô', 'õ', 'ö' -> 'o'
                        'ù', 'ú', 'û', 'ü' -> 'u'
                        'ý', 'ÿ' -> 'y'
                        'ñ' -> 'n'
                        'ç' -> 'c'
                        '&' -> " and "
                        else -> char
                    },
                )
            }
        }
        return folded.replace(Regex("[^a-z0-9]+"), " ").trim()
    }
}
