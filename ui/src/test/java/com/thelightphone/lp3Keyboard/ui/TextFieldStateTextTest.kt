package com.thelightphone.lp3Keyboard.ui

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.ui.text.TextRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.StringWriter

class TextFieldStateTextTest {

    private fun stateText(text: String, cursor: Int = text.length) =
        TextFieldStateText(TextFieldState(text, TextRange(cursor)))

    @Test
    fun `textBeforeCursor counts code points, not utf-16 units`() {
        val text = stateText("a😀bc")
        assertEquals("bc", text.textBeforeCursor(2).toString())
        // an emoji is two utf-16 units but one code point, so it's never cut in half
        assertEquals("a😀", stateText("a😀bc", cursor = 3).textBeforeCursor(2).toString())
    }

    @Test
    fun `deleteBeforeCursor removes whole code points`() {
        val state = TextFieldState("hi😀", TextRange(4))
        val text = TextFieldStateText(state)
        text.deleteBeforeCursor(1)
        assertEquals("hi", state.text.toString())
        text.deleteBeforeCursor(10)
        assertEquals("", state.text.toString())
        assertEquals(0, state.selection.min)
    }

    @Test
    fun `setAll replaces everything and puts the cursor at the end`() {
        val state = TextFieldState("old", TextRange(1))
        TextFieldStateText(state).setAll("new")
        assertEquals("new", state.text.toString())
        assertEquals(3, state.selection.min)
    }

    @Test
    fun `writeAll writes the whole text`() {
        val written = StringWriter().use { writer ->
            stateText("hello").writeAll(writer)
            writer.toString()
        }
        assertEquals("hello", written)
    }

    @Test
    fun `textIfShorterThan returns null above the limit`() {
        val text = stateText("hello")
        assertEquals("hello", text.textIfShorterThan(5))
        assertNull(text.textIfShorterThan(4))
    }

    @Test
    fun `moveCursor stays inside the text`() {
        val state = TextFieldState("abc", TextRange(0))
        val text = TextFieldStateText(state)
        text.moveCursor(1)
        assertEquals(1, state.selection.min)
        text.moveCursor(10)
        assertEquals(3, state.selection.min)
        text.moveCursor(-5)
        assertEquals(0, state.selection.min)
    }

    @Test
    fun `moveCursor never lands inside an emoji`() {
        val state = TextFieldState("a😀b", TextRange(0))
        // offset 2 is between the emoji's two utf-16 units, so the cursor goes after it
        TextFieldStateText(state).moveCursor(2)
        assertEquals(3, state.selection.min)
    }
}
