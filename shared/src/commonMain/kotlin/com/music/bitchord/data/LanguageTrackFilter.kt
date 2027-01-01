package com.music.bitchord.data

import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.ShelfItem

object LanguageTrackFilter {
    private val BENGALI_SCRIPT = Regex("[\\u0980-\\u09FF]")
    private val DEVANAGARI_SCRIPT = Regex("[\\u0900-\\u097F]")
    private val SOUTH_INDIAN_SCRIPTS = Regex("[\\u0B80-\\u0D7F]")
    private val GURMUKHI_SCRIPT = Regex("[\\u0A00-\\u0A7F]")
    private val GUJARATI_SCRIPT = Regex("[\\u0A80-\\u0AFF]")
    private val ODIA_SCRIPT = Regex("[\\u0B00-\\u0B7F]")

    /** The scripts a language's own catalogue is written in, split for attribution. */
    private val TAMIL_SCRIPT = Regex("[\\u0B80-\\u0BFF]")
    private val TELUGU_SCRIPT = Regex("[\\u0C00-\\u0C7F]")
    private val KANNADA_SCRIPT = Regex("[\\u0C80-\\u0CFF]")
    private val MALAYALAM_SCRIPT = Regex("[\\u0D00-\\u0D7F]")

    // Canonical language keys. Kept as plain strings because they are persisted
    // in the taste profile and compared against its stored map.
    const val BENGALI = "bengali"
    const val HINDI = "hindi"
    const val PUNJABI = "punjabi"
    const val ENGLISH = "english"
    const val TAMIL = "tamil"
    const val TELUGU = "telugu"
    const val KANNADA = "kannada"
    const val MALAYALAM = "malayalam"
    const val MARATHI = "marathi"
    const val BHOJPURI = "bhojpuri"
    const val GUJARATI = "gujarati"
    const val ODIA = "odia"
    const val URDU = "urdu"

    /** The regional industries filtered when the listener has never played them. */
    val REGIONAL_LANGUAGES: Set<String> = setOf(
        TAMIL, TELUGU, KANNADA, MALAYALAM, MARATHI, BHOJPURI, GUJARATI, ODIA,
    )

    private val NON_BENGALI_KEYWORDS = listOf(
        "hindi", "bollywood", "tamil", "telugu", "malayalam", "kannada",
        "punjabi", "bhojpuri", "haryanvi", "marathi", "urdu", "gujarati",
        "odia", "kollywood", "tollywood", "sandlewood", "mollywood",
        "guru randhawa", "gurjit gill", "lavish dhiman", "yo yo honey singh", "honey singh",
        "badshah", "neha kakkar", "tony kakkar", "diljit dosanjh", "diljit", "ap dhillon",
        "karan aujla", "sidhu moose wala", "sidhu moose", "hardy sandhu", "b praak", "jaani",
        "jubin nautiyal", "atif aslam", "rahat fateh ali khan", "darshan raval",
        "vishal-shekhar", "salim-sulaiman", "shankar-ehsaan-loy", "amit trivedi",
        "himesh reshammiya", "mika singh", "sunidhi chauhan", "udit narayan", "alka yagnik",
        "mohabbatein", "aankhein khuli", "azul", "dunki", "animal", "pathaan", "jawan",
        "kabir singh", "aashiqui", "t-series", "yrf", "yash raj", "sony music india",
        "zee music company", "zee music", "tips official", "saregama hindi", "speed records",
        "white hill music", "desi melodies", "sachin-jigar", "munjya", "nadiyon paar",
        "bhaag johnny", "banjaare", "khesari", "pawan singh", "jasleen royal",
    )

    private val BENGALI_KEYWORDS = listOf(
        "bangla", "bengali", "rabindra", "nazrul", "lalon", "kolkata", "dhaka",
        "anupam roy", "rupam islam", "fossils", "chandrabindoo", "warfaze", "artcell",
        "shironamhin", "tahsan", "habib wahid", "pritom hasan", "minar rahman", "arnob",
        "james", "nagar baul", "ayub bachchu", "lrb", "miles", "aurthohin", "avoidrafa",
        "asif akbar", "balam", "f a sumon", "imran mahmudul", "kona", "nancy",
        "tanveer evan", "monomoy", "lagnajita", "iman chakraborty", "nachiketa",
        "anjan dutt", "srikanto acharya", "subhamita", "lopamudra mitra", "somlata",
        "sahana bajpaie", "bhoomi", "cactus", "lakkhichhara", "crosswinds",
        "moheener ghoraguli", "hemanta mukherjee", "hemanta", "manna dey",
        "kishore kumar bangla", "arijit singh bangla", "shreya ghoshal bangla",
        "svf music", "svf", "g-series", "sangeeta", "laser vision", "soundtek",
        "cd choice", "dhruba music", "coke studio bangla", "hoichoi", "chorki",
        "saregama bengali", "bhalobasha", "valobasha", "valobashbo", "hridoyer",
        "hridoy", "tomar khola hawa", "gaan", "bondhu", "arindom", "sandhya",
    )

    private val NON_HINDI_KEYWORDS = listOf(
        "bangla", "bengali", "rabindra", "nazrul", "lalon", "kolkata",
        "dhaka", "tamil", "telugu", "malayalam", "kannada", "korean",
    )

    private val HINDI_KEYWORDS = listOf(
        "hindi", "bollywood", "arijit singh", "neha kakkar", "badshah",
        "honey singh", "jubin nautiyal", "shreya ghoshal", "atif aslam",
        "sonu nigam", "kumar sanu", "alka yagnik", "udit narayan",
        "lata mangeshkar", "mohammed rafi", "kishore kumar", "t-series",
        "zee music", "sony music", "yrf", "sachin-jigar", "pritam",
        "mithoon", "armaan malik", "darshan raval",
    )

    private val PUNJABI_KEYWORDS = listOf(
        "punjabi", "bhangra", "gurmukhi", "diljit dosanjh", "diljit",
        "ap dhillon", "karan aujla", "sidhu moose wala", "sidhu moose",
        "guru randhawa", "b praak", "ammy virk", "jassie gill", "hardy sandhu",
        "gur sidhu", "cheema y", "harrdy sandhu", "props records", "speed records",
        "white hill music", "humble music", "rehaan records",
    )

    private val TAMIL_KEYWORDS = listOf(
        "tamil", "kollywood", "anirudh", "ar rahman", "a.r. rahman",
        "ilaiyaraaja", "yuvan shankar raja", "sid sriram", "gv prakash",
        "vijay antony", "dhanush", "santhosh narayanan", "harris jayaraj",
        "think music", "sony music south", "saregama tamil",
    )

    private val TELUGU_KEYWORDS = listOf(
        "telugu", "tollywood", "devi sri prasad", "thaman", "s. thaman",
        "ss thaman", "mithoon telugu", "aditya music", "lahari music",
        "t-series telugu", "ram charan", "allu arjun", "mahesh babu",
        "pawan kalyan", "jr ntr", "jf music",
    )

    private val KANNADA_KEYWORDS = listOf(
        "kannada", "sandalwood", "sandlewood", "puneeth rajkumar",
        "darshan thugudeepa", "darshan kannada", "yash kannada",
        "vijay prakash kannada", "arjun janya", "anjani audio",
        "ashwini media", "lahari kannada",
    )

    private val MALAYALAM_KEYWORDS = listOf(
        "malayalam", "mollywood", "muzik247", "saregama malayalam",
        "vineeth sreenivasan", "shaan rahman", "gopi sundar", "deepak dev",
        "prithviraj", "dulquer salmaan", "mohanlal", "mammootty",
    )

    private val MARATHI_KEYWORDS = listOf(
        "marathi", "marathi songs", "ajay atul", "ajay-atul", "bela shende",
        "swapnil bandodkar", "ketaki mategaonkar", "sonali bendre",
        "marathi hits", "marathi romantic", "zee marathi",
    )

    private val BHOJPURI_KEYWORDS = listOf(
        "bhojpuri", "khesari", "khesari lal", "pawan singh", "nirahua",
        "dinesh lal yadav", "bhojpuri hits", "bhojpuri songs",
    )

    private val GUJARATI_KEYWORDS = listOf(
        "gujarati", "garba", "dandiya", "gujarati songs", "kinjal dave",
        "falguni pathak", "sachin-jigar gujarati", "shemaroo gujarati",
    )

    private val ODIA_KEYWORDS = listOf(
        "odia", "oriya", "odia songs", "olaa music", "sarthak music",
        "humar studio", "odia romantic",
    )

    private val URDU_KEYWORDS = listOf(
        "urdu", "ghazal", "nusrat fateh ali khan", "rahat fateh ali khan",
        "jagjit singh", "ghulam ali", "mehdi hassan",
    )
    private val LATIN_SCRIPT = Regex("[A-Za-z]")

    /**
     * Romanized title words that attribute a Latin-script track to its
     * language. Most Bengali/Hindi/Punjabi catalogue rows are romanized
     * ("Elo Elo", "Patola", "Banjaara Mai Tera"); classifying every
     * unattributed Latin title as English poisoned the taste profile with
     * English affinity and made the regional filter toothless. Matched on
     * word boundaries only, and only words distinctive enough not to occur
     * in ordinary English titles.
     */
    private val ROMANIZED_BENGALI_WORDS = setOf(
        "bhalobasha", "valobasha", "bhalobashi", "tumi", "tomar", "tomake",
        "amar", "amake", "hridoy", "hridoyer", "bondhu", "gaan", "bhalo",
        "moner", "praner", "chokh", "brishti", "akash", "nodi", "pakhi",
        "shondha", "shopno", "jibon", "kokhon", "ekhon", "chole", "elo elo",
        "bhalo laga", "mon kharap", "kemon acho", "ami tomake",
    )
    private val ROMANIZED_HINDI_WORDS = setOf(
        "ishq", "dil", "tere", "tera", "meri", "mera", "mohabbat", "pyaar",
        "pyar", "banjaara", "banjara", "aashiqui", "deewana", "sanam",
        "zindagi", "khuda", "tum hi ho", "kaise", "kyun", "nahi", "jaane",
        "channa", "sajna", "balma", "piya", "raataan", "lamha", "silsila",
    )
    private val ROMANIZED_PUNJABI_WORDS = setOf(
        "patola", "munda", "mundya", "soniye", "gabru", "jatt", "sardar",
        "nachdi", "kudiye", "heeriye", "challa", "pind", "laung", "jhanjar",
        "sohniye", "mutiyar", "giddha", "balle", "shava",
    )

    /** Positive evidence for English: known acts/labels and title words. */
    private val ENGLISH_KEYWORDS = listOf(
        "imagine dragons", "ed sheeran", "taylor swift", "billie eilish",
        "the weeknd", "dua lipa", "bruno mars", "adele", "coldplay",
        "one direction", "maroon 5", "shawn mendes", "justin bieber",
        "selena gomez", "ariana grande", "eminem", "drake", "post malone",
        "linkin park", "alan walker", "marshmello", "sia", "rihanna",
        "beyonce", "lady gaga", "katy perry", "miley cyrus", "harry styles",
        "mariah carey", "whitney houston", "celine dion", "madonna",
        "michael jackson", "elton john", "queen", "abba", "backstreet boys",
        "westlife", "shakira", "enrique iglesias", "charlie puth",
        "sam smith", "lana del rey", "arctic monkeys", "the chainsmokers",
    )

    /**
     * English function words: two or more in a Latin title is positive
     * English evidence ("When You Believe"), while a lone romanized
     * regional word ("Monpura", "Laavan") carries none and must not be
     * claimed for an English mix.
     */
    private val ENGLISH_FUNCTION_WORDS = setOf(
        "the", "you", "your", "when", "what", "with", "without", "all",
        "my", "me", "i", "of", "to", "and", "in", "on", "for", "is",
        "are", "be", "believe", "know", "like", "just", "only", "more",
        "than", "this", "that", "it", "we", "us", "go", "come", "back",
        "over", "under", "again", "still", "now", "then", "here", "there",
    )
    private val ENGLISH_TITLE_WORDS = setOf(
        "love", "night", "heart", "dream", "dreams", "baby", "dance",
        "fire", "stay", "never", "forever", "lonely", "beautiful", "summer",
        "midnight", "electric", "golden", "wild", "free", "without",
        "someone", "everything", "nothing", "always", "tonight", "alive",
        "broken", "falling", "believer", "thunder", "perfect", "shape of you",
    )

    private fun containsWord(text: String, words: Set<String>): Boolean {
        val tokens = text.split(Regex("[^a-z0-9]+")).filter { it.isNotBlank() }.toSet()
        return words.any { word ->
            if (' ' in word) text.contains(word) else word in tokens
        }
    }

    /**
     * Bengali markers safe enough to attribute a track to the language.
     *
     * [BENGALI_KEYWORDS] is used to *accept* a track into the Bengali
     * category and can afford a loose word like "james" or "nancy"; that same
     * looseness in a filter would hide an English song whose artist happens to
     * be called James. Attribution therefore uses only the markers that name
     * the language, an industry or a Bengali-only act.
     */
    private val BENGALI_DETECT_KEYWORDS = listOf(
        "bangla", "bengali", "rabindra", "nazrul", "lalon", "kolkata", "dhaka",
        "anupam roy", "rupam islam", "fossils", "chandrabindoo", "warfaze",
        "artcell", "shironamhin", "tahsan", "habib wahid", "pritom hasan",
        "minar rahman", "arnob", "nagar baul", "ayub bachchu", "lrb", "miles",
        "aurthohin", "avoidrafa", "asif akbar", "balam", "f a sumon",
        "imran mahmudul", "tanveer evan", "monomoy", "lagnajita",
        "iman chakraborty", "nachiketa", "anjan dutt", "srikanto acharya",
        "subhamita", "lopamudra mitra", "somlata", "sahana bajpaie", "bhoomi",
        "cactus", "lakkhichhara", "crosswinds", "moheener ghoraguli",
        "hemanta mukherjee", "manna dey", "svf music", "g-series", "soundtek",
        "coke studio bangla", "hoichoi", "chorki", "saregama bengali",
        "bhalobasha", "valobasha", "tomar khola hawa",
    )

    /**
     * Which language a track reads as, or null when nothing identifies it.
     *
     * Script wins over keywords: a Tamil title is Tamil whatever its channel
     * says. Devanagari is Hindi unless a Marathi marker appears, because both
     * languages share the script and the marker is the only evidence available
     * from a title. Latin-script Hindi/Punjabi tracks are attributed from their
     * artist and release keywords, and anything still unclaimed stays null —
     * treated as global rather than guessed into a region the listener never
     * played.
     */
    fun detectLanguage(title: String, artist: String? = null, subtitle: String? = null): String? {
        val full = "$title ${artist.orEmpty()} ${subtitle.orEmpty()}".lowercase()

        if (BENGALI_SCRIPT.containsMatchIn(full)) return BENGALI
        if (TAMIL_SCRIPT.containsMatchIn(full)) return TAMIL
        if (TELUGU_SCRIPT.containsMatchIn(full)) return TELUGU
        if (KANNADA_SCRIPT.containsMatchIn(full)) return KANNADA
        if (MALAYALAM_SCRIPT.containsMatchIn(full)) return MALAYALAM
        if (GURMUKHI_SCRIPT.containsMatchIn(full)) return PUNJABI
        if (GUJARATI_SCRIPT.containsMatchIn(full)) return GUJARATI
        if (ODIA_SCRIPT.containsMatchIn(full)) return ODIA
        if (DEVANAGARI_SCRIPT.containsMatchIn(full)) {
            return if (MARATHI_KEYWORDS.any { full.contains(it) }) MARATHI else HINDI
        }

        // Latin script: the marker has to be specific enough not to swallow a
        // neighbouring industry, so the narrower lists are asked first.
        return when {
            BHOJPURI_KEYWORDS.any { full.contains(it) } -> BHOJPURI
            TAMIL_KEYWORDS.any { full.contains(it) } -> TAMIL
            TELUGU_KEYWORDS.any { full.contains(it) } -> TELUGU
            KANNADA_KEYWORDS.any { full.contains(it) } -> KANNADA
            MALAYALAM_KEYWORDS.any { full.contains(it) } -> MALAYALAM
            MARATHI_KEYWORDS.any { full.contains(it) } -> MARATHI
            GUJARATI_KEYWORDS.any { full.contains(it) } -> GUJARATI
            ODIA_KEYWORDS.any { full.contains(it) } -> ODIA
            PUNJABI_KEYWORDS.any { full.contains(it) } -> PUNJABI
            BENGALI_DETECT_KEYWORDS.any { full.contains(it) } -> BENGALI
            URDU_KEYWORDS.any { full.contains(it) } -> URDU
            HINDI_KEYWORDS.any { full.contains(it) } -> HINDI
            // Romanized regional titles before English: "Patola" is Punjabi,
            // "Banjaara Mai Tera" Hindi, "Elo Elo" Bengali — none of them
            // is evidence the listener plays English.
            containsWord(full, ROMANIZED_PUNJABI_WORDS) -> PUNJABI
            containsWord(full, ROMANIZED_BENGALI_WORDS) -> BENGALI
            containsWord(full, ROMANIZED_HINDI_WORDS) -> HINDI
            ENGLISH_KEYWORDS.any { full.contains(it) } -> ENGLISH
            containsWord(full, ENGLISH_TITLE_WORDS) -> ENGLISH
            // Unattributed Latin is unknown/global, never guessed English.
            else -> null
        }
    }

    /**
     * Whether a track in [title]/[artist]/[subtitle] belongs to one of the
     * languages the listener actually plays.
     *
     * An empty [allowedLanguages] means nothing is known about the listener, so
     * nothing is filtered. A track nothing can attribute (null language) is
     * global and always allowed. Once the profile has language evidence, every
     * identified language is checked, not only regional-script catalogues.
     */
    fun isAllowedFor(
        allowedLanguages: Set<String>,
        title: String,
        artist: String? = null,
        subtitle: String? = null,
    ): Boolean {
        if (allowedLanguages.isEmpty()) return true
        val language = detectLanguage(title, artist, subtitle) ?: return true
        if (language == ENGLISH && "global" in allowedLanguages) return true
        return language in allowedLanguages
    }

    /** Canonical key for a display label ("English" -> [ENGLISH]), or null. */
    fun keyForLabel(label: String): String? = when (label.trim().lowercase()) {
        "bengali", "bangla" -> BENGALI
        "hindi" -> HINDI
        "punjabi" -> PUNJABI
        "english" -> ENGLISH
        "tamil" -> TAMIL
        "telugu" -> TELUGU
        "kannada" -> KANNADA
        "malayalam" -> MALAYALAM
        "marathi" -> MARATHI
        "bhojpuri" -> BHOJPURI
        "gujarati" -> GUJARATI
        "odia" -> ODIA
        "urdu" -> URDU
        else -> null
    }

    /**
     * Strict membership for a named-language mix: the track must read
     * as [language], not merely fail to read as something else. This
     * is the opposite default from [isAllowedFor] (unknown = global):
     * an English Mix seeded/filled from unknown-Latin rows is how
     * "Aamar Gaan" and "Monpura" landed on English/Hindi cards.
     *
     * [allowUnattributedLatin] is provenance evidence, for rows a
     * language-specific search ("Hindi hits songs") returned: an
     * unattributed Latin row from that query may join, but a row
     * positively attributed to another language never does. English
     * never takes unattributed rows on provenance alone — every
     * regional catalogue is romanized Latin, so that door is exactly
     * the leak; English needs positive evidence (known act, English
     * title words, or two function words).
     */
    fun matchesLanguage(
        language: String,
        title: String,
        artist: String? = null,
        subtitle: String? = null,
        allowUnattributedLatin: Boolean = false,
    ): Boolean {
        val key = keyForLabel(language) ?: language.trim().lowercase()
        val detected = detectLanguage(title, artist, subtitle)
        if (detected != null) return detected == key
        // Unattributed from here on.
        return when (key) {
            BENGALI -> isBengali(title, artist, subtitle)
            ENGLISH -> {
                val tokens = title.lowercase()
                    .split(Regex("[^a-z0-9]+")).filter { it.isNotBlank() }
                tokens.count { it in ENGLISH_FUNCTION_WORDS } >= 2
            }
            else -> allowUnattributedLatin &&
                LATIN_SCRIPT.containsMatchIn("$title ${artist.orEmpty()}")
        }
    }

    fun labelFor(language: String): String = when (language.lowercase()) {
        BENGALI -> "Bengali"
        HINDI -> "Hindi"
        PUNJABI -> "Punjabi"
        ENGLISH -> "English"
        TAMIL -> "Tamil"
        TELUGU -> "Telugu"
        KANNADA -> "Kannada"
        MALAYALAM -> "Malayalam"
        MARATHI -> "Marathi"
        BHOJPURI -> "Bhojpuri"
        GUJARATI -> "Gujarati"
        ODIA -> "Odia"
        URDU -> "Urdu"
        else -> language.replaceFirstChar { it.uppercase() }
    }

    fun isBengali(title: String, artist: String?, subtitle: String? = null): Boolean {
        val full = "$title ${artist.orEmpty()} ${subtitle.orEmpty()}".lowercase()

        // 1. Any non-Bengali native scripts (Hindi/Devanagari, South Indian, Punjabi, Gujarati, Odia) are rejected
        if (DEVANAGARI_SCRIPT.containsMatchIn(full) ||
            SOUTH_INDIAN_SCRIPTS.containsMatchIn(full) ||
            GURMUKHI_SCRIPT.containsMatchIn(full) ||
            GUJARATI_SCRIPT.containsMatchIn(full) ||
            ODIA_SCRIPT.containsMatchIn(full)
        ) {
            return false
        }

        // 2. Reject explicit non-Bengali tags/artists
        for (kw in NON_BENGALI_KEYWORDS) {
            if (full.contains(kw)) {
                return false
            }
        }

        // 3. Native Bengali script is automatically accepted
        if (BENGALI_SCRIPT.containsMatchIn(full)) {
            return true
        }

        // 4. Check for known Bengali artists, keywords or tags
        for (kw in BENGALI_KEYWORDS) {
            if (full.contains(kw)) {
                return true
            }
        }

        // Strictly NO unverified tracks in Bengali category
        return false
    }

    fun isHindi(title: String, artist: String?, subtitle: String? = null): Boolean {
        val full = "$title ${artist.orEmpty()} ${subtitle.orEmpty()}".lowercase()

        // 1. Reject Bengali and South Indian scripts
        if (BENGALI_SCRIPT.containsMatchIn(full) || SOUTH_INDIAN_SCRIPTS.containsMatchIn(full)) {
            return false
        }

        // 2. Reject explicit Bengali tags
        for (kw in NON_HINDI_KEYWORDS) {
            if (full.contains(kw)) {
                return false
            }
        }

        // 3. Devanagari script is accepted
        if (DEVANAGARI_SCRIPT.containsMatchIn(full)) {
            return true
        }

        // 4. Hindi keywords / artists
        for (kw in HINDI_KEYWORDS) {
            if (full.contains(kw)) {
                return true
            }
        }

        return true
    }

    fun isBengaliCategory(categoryTitle: String): Boolean {
        val cat = categoryTitle.lowercase()
        return cat.contains("bengali") || cat.contains("bangla") || cat.contains("বাংলা")
    }

    fun isHindiCategory(categoryTitle: String): Boolean {
        val cat = categoryTitle.lowercase()
        return cat.contains("hindi") || cat.contains("bollywood") || cat.contains("হিন্দি") || cat.contains("বলিউড")
    }

    fun matchesCategory(categoryTitle: String, title: String, artist: String?, subtitle: String? = null): Boolean {
        return when {
            isBengaliCategory(categoryTitle) -> isBengali(title, artist, subtitle)
            isHindiCategory(categoryTitle) -> isHindi(title, artist, subtitle)
            else -> true
        }
    }

    fun filterShelfItems(categoryTitle: String, items: List<ShelfItem>): List<ShelfItem> {
        if (!isBengaliCategory(categoryTitle) && !isHindiCategory(categoryTitle)) return items
        return items.filter { matchesCategory(categoryTitle, it.title, it.subtitle, null) }
    }

    fun filterSongs(categoryTitle: String, songs: List<Song>): List<Song> {
        if (!isBengaliCategory(categoryTitle) && !isHindiCategory(categoryTitle)) return songs
        return songs.filter { matchesCategory(categoryTitle, it.title, it.artist, it.albumName) }
    }
}
