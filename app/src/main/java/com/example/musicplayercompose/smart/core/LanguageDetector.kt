package com.example.musicplayercompose.smart.core

/**
 * Best-effort language guess for a track. No provider exposes song language, so it combines three signals,
 * strongest first: the script of the title/artist, genre names ("punjabi pop", "filmi", "qawwali"), and
 * common romanised words. Users can correct the result in their taste profile.
 */
object LanguageDetector {

    const val URDU = "Urdu"
    const val HINDI = "Hindi"
    const val URDU_HINDI = "Urdu/Hindi"
    const val PUNJABI = "Punjabi"
    const val ENGLISH = "English"

    private val urduOnlyLetters = Regex("[\\u0679\\u0688\\u0691\\u06BA\\u06BE\\u06C1\\u06D2\\u06CC]")
    private val arabicScript = Regex("[\\u0600-\\u06FF\\u0750-\\u077F\\uFB50-\\uFDFF\\uFE70-\\uFEFF]")
    private val devanagari = Regex("[\\u0900-\\u097F]")
    private val gurmukhi = Regex("[\\u0A00-\\u0A7F]")
    private val bengali = Regex("[\\u0980-\\u09FF]")
    private val tamil = Regex("[\\u0B80-\\u0BFF]")
    private val telugu = Regex("[\\u0C00-\\u0C7F]")
    private val hangul = Regex("[\\uAC00-\\uD7AF\\u1100-\\u11FF]")
    private val kana = Regex("[\\u3040-\\u30FF]")
    private val han = Regex("[\\u4E00-\\u9FFF]")
    private val cyrillic = Regex("[\\u0400-\\u04FF]")
    private val greek = Regex("[\\u0370-\\u03FF]")
    private val thai = Regex("[\\u0E00-\\u0E7F]")
    private val hebrew = Regex("[\\u0590-\\u05FF]")

    private val genreHints: List<Pair<Regex, String>> = listOf(
        Regex("punjabi|bhangra|desi hip hop|pollywood") to PUNJABI,
        Regex("pakistani|urdu|qawwali|ghazal|sufi|coke studio|lollywood") to URDU,
        Regex("bollywood|filmi|hindi|indian pop|desi pop|indi(e)? ?pop india") to HINDI,
        Regex("tamil|kollywood") to "Tamil",
        Regex("telugu|tollywood") to "Telugu",
        Regex("bengali|bangla") to "Bengali",
        Regex("k-pop|k-rap|korean") to "Korean",
        Regex("j-pop|j-rock|anime|japanese") to "Japanese",
        Regex("c-pop|mandopop|cantopop|chinese") to "Chinese",
        Regex("arab|khaleeji|rai\\b") to "Arabic",
        Regex("turk") to "Turkish",
        Regex("persian|iranian") to "Persian",
        Regex("latin|reggaeton|spanish|flamenco|bachata|cumbia|salsa|urbano") to "Spanish",
        Regex("brazil|mpb|sertanejo|bossa|funk carioca|portugu") to "Portuguese",
        Regex("french|chanson|variete francaise") to "French",
        Regex("german|schlager|deutsch") to "German",
        Regex("italian") to "Italian",
        Regex("russian") to "Russian",
        Regex("afrobeats|nigerian|naija") to ENGLISH
    )

    private val punjabiWords = setOf(
        "mainu", "tainu", "menu", "naal", "kudi", "munda", "jatt", "gabru", "sohneya", "sohni", "nachdi",
        "tere", "kardi", "karda", "vich", "ni", "yaar", "chann", "mutiyaar", "jind", "akhiyan", "dildaar", "pind"
    )
    private val hindustaniWords = setOf(
        "dil", "mera", "meri", "mere", "tera", "teri", "tum", "tujhe", "mujhe", "hum", "pyar", "pyaar", "ishq",
        "mohabbat", "jaan", "sajna", "mahi", "nahi", "hai", "hain", "kya", "zindagi", "khuda", "dua", "rang",
        "aankhein", "aankhon", "yaadein", "tujh", "kahin", "tanha", "sanam", "jaana", "aaja", "raat", "baarish",
        "chand", "pal", "safar", "dhoom", "naina", "humsafar", "judaai", "kyun", "tu", "hoon", "piya", "sapne"
    )
    private val englishWords = setOf(
        "the", "you", "love", "me", "my", "i", "of", "and", "in", "to", "your", "we", "it", "is", "on", "all",
        "don't", "dont", "night", "baby", "heart", "time", "life", "be", "with", "for", "what", "this", "go", "girl"
    )

    fun detect(title: String?, artist: String?, album: String? = null, genres: Collection<String> = emptyList()): String? {
        val text = listOfNotNull(title, artist, album).joinToString(" ")
        scriptLanguage(text)?.let { return it }

        val genreText = genres.joinToString(" ").lowercase()
        if (genreText.isNotBlank()) {
            genreHints.firstOrNull { (pattern, _) -> pattern.containsMatchIn(genreText) }?.let { return it.second }
        }

        val words = TextNormalizer.basic(listOfNotNull(title, album).joinToString(" ")).split(' ').filter { it.isNotBlank() }
        if (words.isEmpty()) return null
        val punjabi = words.count { it in punjabiWords }
        val hindustani = words.count { it in hindustaniWords }
        val english = words.count { it in englishWords }
        return when {
            punjabi >= 1 && punjabi >= hindustani && punjabi > english -> PUNJABI
            hindustani >= 1 && hindustani > english -> URDU_HINDI
            english >= 1 -> ENGLISH
            else -> null
        }
    }

    private fun scriptLanguage(text: String): String? {
        if (text.isBlank()) return null
        return when {
            gurmukhi.containsMatchIn(text) -> PUNJABI
            devanagari.containsMatchIn(text) -> HINDI
            arabicScript.containsMatchIn(text) -> if (urduOnlyLetters.containsMatchIn(text)) URDU else "Arabic"
            bengali.containsMatchIn(text) -> "Bengali"
            tamil.containsMatchIn(text) -> "Tamil"
            telugu.containsMatchIn(text) -> "Telugu"
            hangul.containsMatchIn(text) -> "Korean"
            kana.containsMatchIn(text) -> "Japanese"
            han.containsMatchIn(text) -> "Chinese"
            cyrillic.containsMatchIn(text) -> "Russian"
            greek.containsMatchIn(text) -> "Greek"
            thai.containsMatchIn(text) -> "Thai"
            hebrew.containsMatchIn(text) -> "Hebrew"
            else -> null
        }
    }
}
