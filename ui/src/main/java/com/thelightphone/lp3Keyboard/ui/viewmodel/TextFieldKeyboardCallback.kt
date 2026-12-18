package com.thelightphone.lp3Keyboard.ui.viewmodel

import android.text.InputType
import android.text.TextUtils
import androidx.compose.foundation.text.input.TextFieldState
import com.thelightphone.lp3Keyboard.ui.EditAction
import com.thelightphone.lp3Keyboard.ui.EditableText
import com.thelightphone.lp3Keyboard.ui.SpecialKey
import com.thelightphone.lp3Keyboard.ui.countCodePoints
import com.thelightphone.lp3Keyboard.ui.TextFieldStateText
import kotlinx.coroutines.flow.MutableSharedFlow

/** the clipboard behind the edit menu, e.g. the system's ClipboardManager */
interface KeyboardClipboard {
    fun getText(): CharSequence?
    fun setText(text: CharSequence)
}

/** an edit-menu action that couldn't go through; the screen shows a message for each */
enum class EditError {
    /** the text is too long for the clipboard */
    TooLargeToCopy,
}

/**
 * Applies LP3 keyboard events to [target], editing at its cursor the way the IME edits through an
 * InputConnection. Shared by the keyboard app's full-screen text entry and imported by the SDK's
 * embedded editor.
 *
 * @param singleLine whether the return key calls [onReturn] instead of adding a line break, and
 * text set or pasted has its line breaks made spaces. Settable, so one callback can serve editing
 * sessions of both kinds
 * @param onHaptic called whenever a key goes down, meant to buzz if haptics enabled
 * @param onCapsModeChange given whether the next letter starts a sentence, after every edit and
 * [updateCapsMode]. null leaves caps alone
 * @param clipboard where copy and paste go. null makes them do nothing
 * @param onEditError called when an edit-menu action couldn't go through, e.g. copying a document
 * over [CLIPBOARD_LIMIT]. The default does nothing
 */
open class EditableTextKeyboardCallback<Text : EditableText>(
    val target: Text,
    var singleLine: Boolean = false,
    private val onReturn: () -> Unit = {},
    private val onHaptic: () -> Unit = {},
    private val onCapsModeChange: ((Boolean) -> Unit)? = null,
    private val clipboard: KeyboardClipboard? = null,
    private val onEditError: (EditError) -> Unit = {},
) : Lp3RepeatableKeyboardCallback {

    /**
     * emits a unit after every edit — [insert], [deleteChar], [deleteWord], [setText] and
     * [paste] (but not after [updateCapsMode]). The multi-line list collects it to bring the
     * cursor back into view. tryEmit drops the emit when the buffer is full, and the next edit's
     * emit corrects a missed one.
     */
    val edits = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    private companion object {
        /** code points read before the cursor to work out the caps mode */
        const val CAPS_SCAN_CHARS = 64

        /** code points read before the cursor to find a word boundary, doubled until one turns up */
        const val WORD_SCAN_START = 256

        /** characters an edit-menu copy may hold; a document over this isn't copied */
        const val CLIPBOARD_LIMIT = 100_000
    }

    /**
     * replaces all the text with [text] and puts the cursor at the end. a single line gets spaces for line breaks
     */
    fun setText(text: CharSequence) {
        target.setAll(if (singleLine) text.lines().joinToString(" ") else text)
        updateCapsMode()
        edits.tryEmit(Unit)
    }

    /** replaces the selection with [text]. a single line gets spaces for line breaks */
    fun paste(text: CharSequence) =
        insert(if (singleLine) text.lines().joinToString(" ") else text.toString())

    /**
     * cursor moves happen on the concrete target (see EditableText), so the UI calls this after one
     */
    fun updateCapsMode() {
        val onCapsModeChange = onCapsModeChange ?: return
        // only the few characters before the cursor matter, so read those, not the whole text
        val before = target.textBeforeCursor(CAPS_SCAN_CHARS)
        val caps = TextUtils.getCapsMode(
            before,
            before.length,
            InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        )
        onCapsModeChange(caps != 0)
    }

    /** edits made on the concrete target, not through keys (a picked spelling suggestion): the
     *  caps mode follows the new cursor, and [edits] fires like it does for a typed key */
    fun onTargetEdited() {
        updateCapsMode()
        edits.tryEmit(Unit)
    }

    override fun onKeyPressed(code: Int) = onHaptic()

    override fun onSpecialKeyPressed(key: SpecialKey) {
        onHaptic()
        if (key == SpecialKey.Space) insert(" ")
    }

    override fun onKeyReleased(code: Int) = insert(buildString { appendCodePoint(code) })

    override fun onSpecialKeyReleased(key: SpecialKey) {
        when (key) {
            SpecialKey.Backspace -> deleteChar()
            SpecialKey.Return -> if (singleLine) onReturn() else insert("\n")
            else -> Unit
        }
    }

    override fun onKeyLongPressed(code: Int) = Unit

    override fun onSpecialKeyLongPressed(key: SpecialKey) {
        if (key == SpecialKey.Backspace) deleteWord()
    }

    override fun onSubmitWord(word: CharSequence) = insert(word.toString())

    override fun onEditAction(action: EditAction) {
        when (action) {
            // all of it for now, there's no selection yet. a document with any gap gives null,
            // and so does one over the limit; either way the error goes to the host
            EditAction.Copy -> {
                val text = target.textIfShorterThan(CLIPBOARD_LIMIT)
                if (text == null) {
                    onEditError(EditError.TooLargeToCopy)
                } else {
                    try {
                        clipboard?.setText(text)
                    } catch (_: Exception) {
                        // e.g. TransactionTooLargeException from a different limit
                        onEditError(EditError.TooLargeToCopy)
                    }
                }
            }
            EditAction.Paste -> clipboard?.getText()?.let(::paste)
            EditAction.Clear -> setText("")
        }
    }

    override fun onKeyRepeated(code: Int) = onKeyReleased(code)

    override fun onSpecialKeyRepeated(specialKey: SpecialKey) {
        when (specialKey) {
            SpecialKey.Space -> insert(" ")
            SpecialKey.Backspace -> deleteWord()
            else -> Unit
        }
    }

    /** replaces the selection (usually just the cursor) with [text] */
    private fun insert(text: String) {
        target.insertAtCursor(text)
        updateCapsMode()
        edits.tryEmit(Unit)
    }

    private fun deleteChar() {
        // a whole code point, so emoji don't leave half a surrogate pair behind
        target.deleteBeforeCursor(1)
        updateCapsMode()
        edits.tryEmit(Unit)
    }

    private fun deleteWord() {
        deleteWordBeforeCursor()
        edits.tryEmit(Unit)
    }

    /**
     * back to the start of the word before the cursor, along with any spaces after it. reads a
     * window of the text before the cursor, doubling it until a word boundary turns up or the
     * window covers all the text, so the whole document is never read into memory at once
     */
    private fun deleteWordBeforeCursor() {
        var scanned = WORD_SCAN_START
        while (true) {
            val before = target.textBeforeCursor(scanned)
            // the boundary is the last whitespace before any trailing spaces
            val trimmed = before.trimEnd()
            val lastSpace = trimmed.indexOfLast { it.isWhitespace() }
            if (lastSpace >= 0) {
                val kept = countCodePoints(trimmed, 0, lastSpace + 1)
                target.deleteBeforeCursor(countCodePoints(before, 0, before.length) - kept)
                return
            }
            if (countCodePoints(before, 0, before.length) < scanned) {
                // the window covered all the text and there's no word boundary in it
                target.deleteBeforeCursor(countCodePoints(before, 0, before.length))
                return
            }
            scanned *= 2
        }
    }

}

class TextFieldKeyboardCallback(
    val state: TextFieldState,
    singleLine: Boolean = false,
    onReturn: () -> Unit = {},
    onHaptic: () -> Unit = {},
    onCapsModeChange: ((Boolean) -> Unit)? = null,
    // the top-level type, so callers can pass either it or the nested one below
    clipboard: com.thelightphone.lp3Keyboard.ui.viewmodel.KeyboardClipboard? = null,
) : EditableTextKeyboardCallback<TextFieldStateText>(
    TextFieldStateText(state),
    singleLine,
    onReturn,
    onHaptic,
    onCapsModeChange,
    clipboard
) {
    /** keeps TextFieldKeyboardCallback.KeyboardClipboard working for the SDK, since nested types
     * aren't inherited from the base class */
    interface KeyboardClipboard : com.thelightphone.lp3Keyboard.ui.viewmodel.KeyboardClipboard

    /** moves the cursor to [offset] in the text, and updates the caps mode */
    fun moveCursor(offset: Int) {
        target.moveCursor(offset)
        updateCapsMode()
    }
}
