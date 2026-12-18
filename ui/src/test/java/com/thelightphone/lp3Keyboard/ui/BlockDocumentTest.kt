package com.thelightphone.lp3Keyboard.ui

import com.thelightphone.lp3Keyboard.ui.document.BlockDocument
import com.thelightphone.lp3Keyboard.ui.document.DefaultBlockDocument
import com.thelightphone.lp3Keyboard.ui.document.TextPosition

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.StringWriter
import kotlin.random.Random

/**
 * Editing behavior of [BlockDocument], with everything in memory (no source file). The
 * loading, dropping and saving behavior is tested in [BlockDocumentLoadingTest] and
 * [ScratchFileTest].
 */
class BlockDocumentTest {

    private companion object {
        const val BLOCK_SIZE = 64 * 1024
    }

    private fun BlockDocument.text(): String = StringWriter().use { writeAll(it); it.toString() }

    @Test
    fun `a new document is empty with the cursor in one empty block`() {
        val doc = DefaultBlockDocument()
        assertEquals(1, doc.entryCount)
        assertEquals("", doc.textAt(0))
        assertEquals(0, doc.cursor!!.offset)
        assertEquals("", doc.text())
    }

    @Test
    fun `the constructor loads its text and puts the cursor at the very end`() {
        val doc = DefaultBlockDocument("one\ntwo\nthree")
        assertEquals("one\ntwo\nthree", doc.text())
        assertEquals(1, doc.entryCount)
        assertEquals("one\ntwo\nthree", doc.textAt(0))
        assertEquals(13, doc.cursor!!.offset)
    }

    @Test
    fun `insert lands at the cursor and moves it after the text`() {
        val doc = DefaultBlockDocument("ac")
        doc.moveCursor(doc.cursor!!.copy(offset = 1))
        doc.insertAtCursor("b")
        assertEquals("abc", doc.text())
        assertEquals(2, doc.cursor!!.offset)
    }

    @Test
    fun `replace swaps a word and puts the cursor after the replacement`() {
        val doc = DefaultBlockDocument("the qiuck fox")
        val blockId = doc.cursor!!.blockId
        assertTrue(doc.replace(TextPosition(blockId, 4), "qiuck", "quick"))
        assertEquals("the quick fox", doc.text())
        assertEquals(9, doc.cursor!!.offset)
        // a longer or shorter replacement shifts the rest of the text
        assertTrue(doc.replace(TextPosition(blockId, 10), "fox", "foxes"))
        assertEquals("the quick foxes", doc.text())
        assertEquals(15, doc.cursor!!.offset)
    }

    @Test
    fun `replace does nothing when the word there has changed`() {
        val doc = DefaultBlockDocument("the qiuck fox")
        val blockId = doc.cursor!!.blockId
        val cursor = doc.cursor
        // edited since the suggestions were shown
        assertFalse(doc.replace(TextPosition(blockId, 4), "quack", "quick"))
        // past the end of the block
        assertFalse(doc.replace(TextPosition(blockId, 11), "fox", "dog"))
        // a block that isn't there (dropped to a gap, or another session's)
        assertFalse(doc.replace(TextPosition(blockId + 1000, 4), "qiuck", "quick"))
        assertEquals("the qiuck fox", doc.text())
        assertEquals(cursor, doc.cursor)
    }

    @Test
    fun `inserting text with line breaks keeps them as ordinary characters`() {
        val doc = DefaultBlockDocument("ac")
        doc.moveCursor(doc.cursor!!.copy(offset = 1))
        doc.insertAtCursor("b\nd")
        assertEquals("ab\ndc", doc.text())
        // the cursor sits right after the inserted text
        assertEquals(4, doc.cursor!!.offset)
    }

    @Test
    fun `backspace deletes whole code points, so emoji never split`() {
        val doc = DefaultBlockDocument("hi😀")
        doc.deleteBeforeCursor(1)
        assertEquals("hi", doc.text())
        assertEquals(2, doc.cursor!!.offset)
        doc.deleteBeforeCursor(10)
        assertEquals("", doc.text())
        assertEquals(0, doc.cursor!!.offset)
        // an emptied block stays where it is; dropFarBlocks removes it
        assertEquals(1, doc.entryCount)
    }

    @Test
    fun `backspace at the start of a block joins the text across the boundary`() {
        // long enough to load as several blocks, with the boundaries at line breaks
        val text = (0 until 20_000).joinToString("\n") { "line$it" }
        val doc = DefaultBlockDocument(text)
        assertTrue(doc.entryCount > 1)
        doc.moveCursor(TextPosition(doc.idAt(1), 0))
        doc.deleteBeforeCursor(1)
        val joined = doc.text()
        // exactly one line break went away...
        assertEquals(19_998, joined.count { it == '\n' })
        // ...the one at the block boundary, between two lines that were separate before
        val match = Regex("line(\\d+)line(\\d+)").find(joined)!!.groupValues
        assertEquals(match[1].toLong() + 1, match[2].toLong())
    }

    @Test
    fun `backspace at a soft boundary deletes the character before it instead of joining`() {
        // one line, longer than a block, so the blocks hold pieces of it
        val text = "z".repeat(3 * BLOCK_SIZE + 100)
        val doc = DefaultBlockDocument(text)
        assertTrue(doc.entryCount > 2)
        val entries = doc.entryCount
        doc.moveCursor(TextPosition(doc.idAt(1), 0))
        doc.deleteBeforeCursor(1)
        // the character went away, but nothing joined: it's still one line
        assertEquals(3 * BLOCK_SIZE + 99, doc.text().length)
        assertTrue(doc.text().all { it == 'z' })
        assertEquals(entries, doc.entryCount)
    }

    @Test
    fun `a block splits when it grows past twice the target`() {
        val doc = DefaultBlockDocument("")
        val text = "x".repeat(3 * BLOCK_SIZE + 1)
        doc.insertAtCursor(text)
        assertTrue(doc.entryCount >= 2)
        assertEquals(text.length, doc.text().length)
        // and it all deletes back to empty, across the block boundaries
        doc.deleteBeforeCursor(10 * BLOCK_SIZE)
        assertEquals("", doc.text())
        assertEquals(0, doc.cursor!!.offset)
    }

    @Test
    fun `the cursor stays put across a split when the split is after it`() {
        val doc = DefaultBlockDocument("")
        doc.insertAtCursor("x".repeat(3 * BLOCK_SIZE + 10))
        val text = doc.text()
        assertEquals(3 * BLOCK_SIZE + 10, text.length)
        // the cursor was at the very end; it's still at the very end of the text, which is
        // the end of the last piece's text now
        assertEquals(doc.textAt(doc.entryCount - 1).length, doc.cursor!!.offset)
    }

    @Test
    fun `setAll replaces everything and puts the cursor at the end`() {
        val doc = DefaultBlockDocument("old")
        doc.setAll("new")
        assertEquals("new", doc.text())
        assertEquals(3, doc.cursor!!.offset)
        // a long setAll is split into blocks of about BLOCK_SIZE
        val long = "q".repeat(3 * BLOCK_SIZE + 5)
        doc.setAll(long)
        assertTrue(doc.entryCount >= 2)
        assertEquals(long, doc.text())
        // the cursor is at the end of the last block, which is the end of the text
        assertEquals(doc.textAt(doc.entryCount - 1).length, doc.cursor!!.offset)
    }

    @Test
    fun `textBeforeCursor counts code points, not utf-16 units`() {
        val doc = DefaultBlockDocument("a😀bc")
        doc.moveCursor(doc.cursor!!.copy(offset = 3))
        assertEquals("😀", doc.textBeforeCursor(1).toString())
        assertEquals("a😀", doc.textBeforeCursor(2).toString())
        // the window shrinks when the cursor is near the start
        doc.moveCursor(doc.cursor!!.copy(offset = 1))
        assertEquals("a", doc.textBeforeCursor(5).toString())
        assertEquals("", doc.textBeforeCursor(0).toString())
    }

    @Test
    fun `textIfShorterThan returns null above the limit`() {
        val doc = DefaultBlockDocument("hello")
        assertEquals("hello", doc.textIfShorterThan(5))
        assertNull(doc.textIfShorterThan(4))
        assertNull(doc.textIfShorterThan(-1))
    }

    @Test
    fun `moveCursor clamps to the text and ignores unknown blocks`() {
        val doc = DefaultBlockDocument("abc")
        val position = doc.cursor!!
        doc.moveCursor(position.copy(blockId = 12_345))
        assertEquals(position, doc.cursor)
        doc.moveCursor(position.copy(offset = 100))
        assertEquals(3, doc.cursor!!.offset)
        doc.moveCursor(position.copy(offset = -5))
        assertEquals(0, doc.cursor!!.offset)
    }

    @Test
    fun `moveCursor moves off the middle of a surrogate pair`() {
        val doc = DefaultBlockDocument("a😀b")
        // offset 2 sits between the emoji's halves
        doc.moveCursor(TextPosition(doc.idAt(0), 2))
        assertEquals(3, doc.cursor!!.offset)
    }

    @Test
    fun `the version changes on edits but not on cursor moves`() {
        val doc = DefaultBlockDocument("abc")
        val before = doc.version
        doc.moveCursor(doc.cursor!!.copy(offset = 1))
        assertEquals(before, doc.version)
        doc.deleteBeforeCursor(1)
        assertTrue(doc.version > before)
        doc.insertAtCursor("x")
        assertTrue(doc.version > before)
    }

    @Test
    fun `typing before anything is loaded does nothing`() {
        val doc = DefaultBlockDocument()
        doc.startLoading(10)
        assertNull(doc.cursor)
        doc.insertAtCursor("x")
        doc.deleteBeforeCursor(1)
        assertEquals("", doc.textBeforeCursor(5).toString())
        assertNull(doc.textIfShorterThan(100))
        try {
            doc.writeAll(StringWriter())
            throw AssertionError("writeAll should throw while a gap is unloaded")
        } catch (_: IllegalStateException) {
        }
    }

    @Test
    fun `an empty source loads as one empty block with the cursor in it`() {
        val doc = DefaultBlockDocument()
        doc.startLoading(0)
        assertEquals(1, doc.entryCount)
        assertEquals(0, doc.cursor!!.offset)
        assertEquals("", doc.text())
        assertEquals("", doc.textIfShorterThan(0))
    }

    @Test
    fun `backspace across blocks deletes the character before the boundary`() {
        // two blocks, with the boundary right after a line break
        val doc = DefaultBlockDocument()
        val text = "ab\n" + "c".repeat(3 * BLOCK_SIZE)
        doc.setAll(text)
        assertTrue(doc.entryCount >= 2)
        doc.moveCursor(TextPosition(doc.idAt(1), 0))
        doc.deleteBeforeCursor(1)
        assertEquals("ab" + "c".repeat(3 * BLOCK_SIZE), doc.text())
    }

    @Test
    fun `random edits match a string builder`() {
        val random = Random(System.getProperty("blockdoc.seed")?.toLongOrNull() ?: 20261209)
        val pieces = listOf("a", "b", " ", "\n", "\n\n", "😀", "é", "x".repeat(70_000))
        repeat(25) {
            val doc = DefaultBlockDocument(randomText(random, pieces, 1, 30))
            val sb = StringBuilder(doc.text())
            var at = sb.length // the char index of the cursor in [sb]
            repeat(300) {
                when (random.nextInt(10)) {
                    in 0..5 -> {
                        val s = randomText(random, pieces, 1, 8)
                        doc.insertAtCursor(s)
                        sb.insert(at, s)
                        at += s.length
                    }

                    in 6..8 -> {
                        val count = when (random.nextInt(4)) {
                            0 -> 1
                            1 -> random.nextInt(1, 30)
                            2 -> random.nextInt(1, 1000)
                            else -> random.nextInt(1, 200_000)
                        }
                        doc.deleteBeforeCursor(count)
                        // the same deletion over the plain string, in code points
                        val before = countCodePoints(sb, 0, at)
                        val n = minOf(count, before)
                        if (n > 0) {
                            val start = charIndexOfCodePoint(sb, before - n)
                            sb.delete(start, at)
                            at = start
                        }
                    }

                    else -> {
                        val s = randomText(random, pieces, 0, 10)
                        doc.setAll(s)
                        sb.setLength(0)
                        sb.append(s)
                        at = sb.length
                    }
                }
                assertEquals(sb.toString(), doc.text())
            }
        }
    }

    private fun randomText(random: Random, pieces: List<String>, min: Int, max: Int): String =
        buildString {
            val lines = random.nextInt(min, max + 1)
            repeat(lines) { line ->
                if (line > 0) append('\n')
                // at least one piece per line, so the initial text is never empty: a fresh
                // DefaultBlockDocument("") has no cursor, and the edits would have nothing to do
                repeat(random.nextInt(1, 6)) { append(pieces.random(random)) }
            }
        }

    // the char index of the [column]-th code point of [s]
    private fun charIndexOfCodePoint(s: CharSequence, column: Int): Int {
        var i = 0
        var seen = 0
        while (seen < column && i < s.length) {
            i += Character.charCount(Character.codePointAt(s, i))
            seen++
        }
        return i
    }
}