package com.thelightphone.lp3Keyboard.ui

import android.text.TextUtils
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.ui.text.TextRange
import com.thelightphone.lp3Keyboard.ui.viewmodel.EditableTextKeyboardCallback
import com.thelightphone.lp3Keyboard.ui.viewmodel.EditError
import com.thelightphone.lp3Keyboard.ui.viewmodel.TextFieldKeyboardCallback
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.Writer

class TextFieldKeyboardCallbackTest {

    @Test
    fun `keys insert at the cursor`() {
        val state = TextFieldState("ac", TextRange(1))
        val callback = TextFieldKeyboardCallback(state)
        callback.onKeyReleased('b'.code)
        assertEquals("abc", state.text.toString())
        assertEquals(2, state.selection.min)
    }

    @Test
    fun `keys replace the selection`() {
        val state = TextFieldState("a big dog", TextRange(2, 5))
        val callback = TextFieldKeyboardCallback(state)
        callback.onSubmitWord("small")
        assertEquals("a small dog", state.text.toString())
        assertEquals(7, state.selection.min)
    }

    @Test
    fun `space goes in when pressed, not released`() {
        val state = TextFieldState("a", TextRange(1))
        val callback = TextFieldKeyboardCallback(state)
        callback.onSpecialKeyPressed(SpecialKey.Space)
        assertEquals("a ", state.text.toString())
        callback.onSpecialKeyReleased(SpecialKey.Space)
        assertEquals("a ", state.text.toString())
    }

    @Test
    fun `backspace deletes the character before the cursor`() {
        val state = TextFieldState("abc", TextRange(2))
        val callback = TextFieldKeyboardCallback(state)
        callback.onSpecialKeyReleased(SpecialKey.Backspace)
        assertEquals("ac", state.text.toString())
        assertEquals(1, state.selection.min)
    }

    @Test
    fun `backspace deletes a whole emoji`() {
        val state = TextFieldState("hi😀", TextRange(4))
        val callback = TextFieldKeyboardCallback(state)
        callback.onSpecialKeyReleased(SpecialKey.Backspace)
        assertEquals("hi", state.text.toString())
    }

    @Test
    fun `backspace at the start does nothing`() {
        val state = TextFieldState("abc", TextRange(0))
        val callback = TextFieldKeyboardCallback(state)
        callback.onSpecialKeyReleased(SpecialKey.Backspace)
        assertEquals("abc", state.text.toString())
    }

    @Test
    fun `long press and held backspace delete the word before the cursor`() {
        val state = TextFieldState("one two  three", TextRange(9))
        val callback = TextFieldKeyboardCallback(state)
        callback.onSpecialKeyLongPressed(SpecialKey.Backspace)
        assertEquals("one three", state.text.toString())
        callback.onSpecialKeyRepeated(SpecialKey.Backspace)
        assertEquals("three", state.text.toString())
        assertEquals(0, state.selection.min)
    }

    @Test
    fun `word deletion widens its scan window until it finds a boundary`() {
        // no word boundary in the first 256-code-point window, so the scan has to double
        val text = "a".repeat(600) + " tail"
        val state = TextFieldState(text, TextRange(text.length))
        val callback = TextFieldKeyboardCallback(state)
        callback.onSpecialKeyLongPressed(SpecialKey.Backspace)
        assertEquals("a".repeat(600) + " ", state.text.toString())
        callback.onSpecialKeyLongPressed(SpecialKey.Backspace)
        assertEquals("", state.text.toString())
    }

    @Test
    fun `the callback edits through whatever target it is given`() {
        val target = RecordingTarget("ac", cursor = 2)
        val callback = EditableTextKeyboardCallback(target)
        callback.onKeyReleased('b'.code)
        assertEquals("acb", target.snapshot())
        callback.onSpecialKeyLongPressed(SpecialKey.Backspace)
        assertEquals("", target.snapshot())
    }

    @Test
    fun `caps mode reads only a short window before the cursor, not the whole text`() {
        mockkStatic(TextUtils::class)
        try {
            every { TextUtils.getCapsMode(any(), any(), any()) } returns 0
            val target = RecordingTarget("x".repeat(10_000), cursor = 10_000)
            val callback = EditableTextKeyboardCallback(target, onCapsModeChange = {})
            callback.updateCapsMode()
            assertTrue(target.scans.isNotEmpty())
            assertTrue(target.scans.all { it <= 64 })
        } finally {
            unmockkStatic(TextUtils::class)
        }
    }

    @Test
    fun `return adds a line break to multi line text`() {
        var returned = false
        val state = TextFieldState("a")
        val callback = TextFieldKeyboardCallback(state, onReturn = { returned = true })
        callback.onSpecialKeyReleased(SpecialKey.Return)
        assertEquals("a\n", state.text.toString())
        assertEquals(false, returned)
    }

    @Test
    fun `return in single line text calls onReturn instead`() {
        var returned = false
        val state = TextFieldState("a")
        val callback = TextFieldKeyboardCallback(state, singleLine = true, onReturn = { returned = true })
        callback.onSpecialKeyReleased(SpecialKey.Return)
        assertEquals("a", state.text.toString())
        assertEquals(true, returned)
    }

    @Test
    fun `setText puts the cursor at the end, and a single line gets spaces for line breaks`() {
        val state = TextFieldState("")
        val callback = TextFieldKeyboardCallback(state, singleLine = true)
        callback.setText("one\ntwo\r\nthree")
        assertEquals("one two three", state.text.toString())
        assertEquals(state.text.length, state.selection.min)
    }

    @Test
    fun `caps mode follows the cursor`() {
        mockkStatic(TextUtils::class)
        try {
            // caps wherever the cursor is right after ". "
            every { TextUtils.getCapsMode(any(), any(), any()) } answers {
                val text = firstArg<CharSequence>()
                val offset = secondArg<Int>()
                if (offset == 0 || text.subSequence(0, offset).endsWith(". ")) 1 else 0
            }
            val caps = mutableListOf<Boolean>()
            val callback = TextFieldKeyboardCallback(
                TextFieldState("Hi. there", TextRange(9)),
                onCapsModeChange = { caps += it },
            )
            callback.moveCursor(4)
            callback.onKeyReleased('x'.code)
            assertEquals(listOf(true, false), caps)
        } finally {
            unmockkStatic(TextUtils::class)
        }
    }

    private class FakeClipboard(var clip: CharSequence? = null) :
        TextFieldKeyboardCallback.KeyboardClipboard {
        override fun getText() = clip
        override fun setText(text: CharSequence) {
            clip = text
        }
    }

    @Test
    fun `copy puts all the text on the clipboard`() {
        val clipboard = FakeClipboard()
        val callback = TextFieldKeyboardCallback(TextFieldState("hello", TextRange(2)), clipboard = clipboard)
        callback.onEditAction(EditAction.Copy)
        assertEquals("hello", clipboard.clip)
    }

    @Test
    fun `copy over the clipboard limit reports an error instead`() {
        val clipboard = FakeClipboard()
        val errors = mutableListOf<EditError>()
        val callback = EditableTextKeyboardCallback(
            TextFieldStateText(TextFieldState("a".repeat(100_001))),
            clipboard = clipboard,
            onEditError = { errors.add(it) },
        )
        callback.onEditAction(EditAction.Copy)
        assertEquals(listOf(EditError.TooLargeToCopy), errors)
        assertNull(clipboard.clip)
    }

    @Test
    fun `copy at the clipboard limit goes through`() {
        val clipboard = FakeClipboard()
        val errors = mutableListOf<EditError>()
        val callback = EditableTextKeyboardCallback(
            TextFieldStateText(TextFieldState("a".repeat(100_000))),
            clipboard = clipboard,
            onEditError = { errors.add(it) },
        )
        callback.onEditAction(EditAction.Copy)
        assertEquals(emptyList<EditError>(), errors)
        assertEquals("a".repeat(100_000), clipboard.clip)
    }

    @Test
    fun `paste inserts the clipboard at the cursor`() {
        val state = TextFieldState("ac", TextRange(1))
        val callback = TextFieldKeyboardCallback(
            state,
            clipboard = FakeClipboard("b"),
        )
        callback.onEditAction(EditAction.Paste)
        assertEquals("abc", state.text.toString())
        assertEquals(2, state.selection.min)
    }

    @Test
    fun `paste joins lines on a single line`() {
        val state = TextFieldState("")
        val callback = TextFieldKeyboardCallback(
            state,
            singleLine = true,
            clipboard = FakeClipboard("a\nb"),
        )
        callback.onEditAction(EditAction.Paste)
        assertEquals("a b", state.text.toString())
    }

    @Test
    fun `clear empties the text`() {
        val state = TextFieldState("hello")
        val callback = TextFieldKeyboardCallback(state)
        callback.onEditAction(EditAction.Clear)
        assertEquals("", state.text.toString())
    }

    /** an [EditableText] that records the scan sizes the callback asks for */
    private class RecordingTarget(initial: String, val cursor: Int) : EditableText {
        private val sb = StringBuilder(initial)
        private var at = cursor
        val scans = mutableListOf<Int>()

        fun snapshot(): String = sb.toString()

        override fun insertAtCursor(text: String) {
            sb.replace(at, at, text)
            at += text.length
        }

        override fun deleteBeforeCursor(count: Int) {
            val start = if (at == 0) 0 else Character.offsetByCodePoints(
                sb, at, -minOf(count, countCodePoints(sb, 0, at))
            )
            sb.delete(start, at)
            at = start
        }

        override fun textBeforeCursor(max: Int): CharSequence {
            scans += max
            val start = if (at == 0) 0 else Character.offsetByCodePoints(
                sb, at, -minOf(max, countCodePoints(sb, 0, at))
            )
            return sb.subSequence(start, at)
        }

        override fun setAll(text: CharSequence) {
            sb.setLength(0)
            sb.append(text)
            at = sb.length
        }

        override fun writeAll(out: Writer) {
            out.write(sb.toString())
        }

        override fun textIfShorterThan(limit: Int): CharSequence? =
            sb.toString().takeIf { it.length <= limit }
    }
}
