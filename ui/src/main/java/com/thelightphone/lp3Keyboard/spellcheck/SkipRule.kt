package com.thelightphone.lp3Keyboard.spellcheck

/**
 * A word the spellchecker flagged, in its [text]. May still be filtered out by a [SkipRule]
 * a [word] is a substring of [token], which is a substring of [text]
 * spellcheckers will often flag words when we want to ignore the entire token.
 * a URL is a good example: www.asdfasdf.com -> 'asdfasdf' gets flagged, but it's inside a URL
 * so we don't care. We will set a rule that checks if token is a URL, and then this instance
 * will get filtered out.
 */
class FlaggedWord(val text: String, val misspelling: Misspelling) {
    /** the flagged range's text */
    val word: String get() = text.substring(misspelling.start, misspelling.end)

    /** the run of non-whitespace around the flagged range, as typed. punctuation included */
    val token: String by lazy {
        var from = misspelling.start
        while (from > 0 && !text[from - 1].isWhitespace()) from--
        var to = misspelling.end
        while (to < text.length && !text[to].isWhitespace()) to++
        text.substring(from, to)
    }
}

/**
 * A reason not to show a word the spellchecker flagged. If true, flagged will be dropped
 */
fun interface SkipRule {
    fun skip(flagged: FlaggedWord): Boolean
}

object SkipRules {

    /**
     * a word inside a URL or an email address: the checker splits them on `/`, `:`, `?`, etc,
     * and flags the host names, schemes and slugs. A token counts as a link, once leading
     * brackets or quotes and trailing punctuation are trimmed, when it has `://`, starts with
     * `www.`, or is a domain (dot-separated labels ending in a top-level domain of two or more
     * letters) with an optional path, or an email address.
     */
    object Links : SkipRule {
        // labels of letters, digits and hyphens joined by dots, ending in a letters-only top-level
        // domain; an optional "user@" before it, and an optional path, query, fragment or port after
        private val DOMAIN = Regex("""(?:[^@\s]+@)?[\p{L}\p{N}-]+(?:\.[\p{L}\p{N}-]+)*\.\p{L}{2,}(?:[/?#:]\S*)?""")

        private const val LEADING = "([{<\"'"
        private const val TRAILING = ".,;:!?)]}>\"'"

        internal fun isLink(token: String): Boolean {
            val t = token.trimStart { it in LEADING }.trimEnd { it in TRAILING }
            if (t.isEmpty()) return false
            // shortcuts for common URLS
            if ("://" in t || t.startsWith("www.", ignoreCase = true)) return true
            return DOMAIN.matches(t)
        }
        override fun skip(flagged: FlaggedWord): Boolean = isLink(flagged.token)
    }

    /** the rules [SpellCheckController] runs unless it's given others */
    val default: List<SkipRule> = listOf(Links)
}
