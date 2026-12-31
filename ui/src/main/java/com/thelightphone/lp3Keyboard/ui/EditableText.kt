package com.thelightphone.lp3Keyboard.ui

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.delete
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.ui.text.TextRange
import java.io.Writer

/**
 * Abstraction for editing text. Every operation works relative to the cursor and only touches the text near it.
 *
 * Implementations:
 * * [TextFieldStateText], an adapter over a whole-document Compose [TextFieldState] (in-memory)
 * * [com.thelightphone.lp3Keyboard.ui.document.BlockDocument] the block-backed document for the multi-line mode.
 */
interface EditableText {

    /** replaces the selection (a cursor, for now) with [text] and puts the cursor after it */
    fun insertAtCursor(text: String)

    /** deletes up to [count] code points before the cursor */
    fun deleteBeforeCursor(count: Int)

    /**
     * up to [max] code points before the cursor, for caps mode and word deletion. The returned
     * text ends at the cursor, so it's shorter than [max] only when the cursor is near the start.
     */
    fun textBeforeCursor(max: Int): CharSequence

    /** replaces all the text with [text] and puts the cursor at the end */
    fun setAll(text: CharSequence)

    /** writes the whole text to [out], without ever building it all up in one [String] */
    fun writeAll(out: Writer)

    /** the whole text if it's at most [limit] chars, otherwise null; for copy */
    fun textIfShorterThan(limit: Int): CharSequence?
}

/**
 * An [EditableText] over a [TextFieldState], where the whole text is in memory and positions are
 * plain offsets. Editing behavior matches what the keyboard did before [EditableText] existed.
 */
class TextFieldStateText(val state: TextFieldState) : EditableText {

    override fun insertAtCursor(text: String) {
        state.edit {
            val start = selection.min
            replace(start, selection.max, text)
            selection = TextRange(start + text.length)
        }
    }

    override fun deleteBeforeCursor(count: Int) {
        state.edit {
            val end = selection.min
            if (count <= 0 || end == 0) return@edit
            // count code points, so emoji don't leave half a surrogate pair behind
            val start = Character.offsetByCodePoints(
                state.text, end, -minOf(count, countCodePoints(state.text, 0, end))
            )
            delete(start, end)
            selection = TextRange(start)
        }
    }

    override fun textBeforeCursor(max: Int): CharSequence {
        val end = state.selection.min
        // offsetByCodePoints throws when the offset would move the index past the start, so
        // clamp it to the code points that are actually there
        val start = if (end == 0) 0 else Character.offsetByCodePoints(
            state.text, end, -minOf(max, countCodePoints(state.text, 0, end))
        )
        return state.text.subSequence(start, end)
    }

    override fun setAll(text: CharSequence) {
        state.setTextAndPlaceCursorAtEnd(text.toString())
    }

    override fun writeAll(out: Writer) {
        out.write(state.text.toString())
    }

    override fun textIfShorterThan(limit: Int): CharSequence? =
        state.text.takeIf { it.length <= limit }

    /** puts the cursor at [offset], clamped to the text and never inside a surrogate pair */
    fun moveCursor(offset: Int) {
        state.edit {
            var at = offset.coerceIn(0, length)
            // rounds forward past the second half of an emoji, as BlockDocument does
            if (state.text.isInsideSurrogatePair(at)) at++
            selection = TextRange(at)
        }
    }
}

/**
 * counts the code points in [s] between [from] (inclusive) and [to] (exclusive)
 * a surrogate pair (like an emoji) counts as one
 */

internal fun countCodePoints(s: CharSequence, from: Int, to: Int): Int = Character.codePointCount(s, from, to)

/**
 * whether [index] falls between the two halves of a surrogate pair (one emoji, for example)
 */
internal fun CharSequence.isInsideSurrogatePair(index: Int): Boolean =
    index in 1 until length && Character.isHighSurrogate(this[index - 1]) && Character.isLowSurrogate(this[index])
