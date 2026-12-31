package com.thelightphone.lp3Keyboard.spellcheck

/**
 * Finds misspelled words in a piece of plain text, in one language
 *
 * checks happen off main thread, ensure implementations respond to cancellation
 */
interface SpellChecker {
    val name: String

    /**
     * checks [text], answering with success (the misspelled ranges in [text], in order, or empty)
     * or failure (the check failed to run: no engine, timeout, etc)
     */
    suspend fun check(text: String): Result<List<Misspelling>>

    fun close() {}
}

/**
 * a misspelled range in the checked text: chars [start] (inclusive) to [end] (exclusive).
 *
 * note - implementations should be value-equal (a data class),
 * or every re-check would look like a change.
 */
interface Misspelling {
    val start: Int
    val end: Int

    /** the corrections for the word, best first; empty when there are none. May be slow: the
     *  caller runs it in a coroutine it cancels if the user moves on */
    suspend fun suggestions(): List<String>
}

fun Misspelling(start: Int, end: Int, suggestions: List<String> = emptyList()): Misspelling =
    MisspellingWithSuggestions(start, end, suggestions)

/**
 * Some checkers return suggestions along with the misspelling, so use this class to keep those around
 */
private data class MisspellingWithSuggestions(
    override val start: Int,
    override val end: Int,
    private val known: List<String>,
) : Misspelling {
    override suspend fun suggestions(): List<String> = known
}

/**
 * the misspellings to show in a row whose cursor is at char [cursor] (-1 when the cursor is in
 * another row),except for the one the cursor is inside or at either end of, since that word is
 * still being typed
 */
fun List<Misspelling>.shownWithCursorAt(cursor: Int): List<Misspelling> =
    if (cursor < 0) this else filterNot { cursor in it.start..it.end }

/**
 * the misspelling at caret [offset], or null. Inclusive of ends.
 */
fun List<Misspelling>.at(offset: Int): Misspelling? = firstOrNull { offset in it.start..it.end }
