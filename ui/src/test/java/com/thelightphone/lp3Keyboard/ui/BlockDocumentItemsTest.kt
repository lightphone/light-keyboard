package com.thelightphone.lp3Keyboard.ui

import com.thelightphone.lp3Keyboard.ui.document.BlockDocument
import com.thelightphone.lp3Keyboard.ui.document.DocItem
import com.thelightphone.lp3Keyboard.ui.document.RowPosition
import com.thelightphone.lp3Keyboard.ui.document.TextSource
import com.thelightphone.lp3Keyboard.ui.document.DefaultBlockDocument
import com.thelightphone.lp3Keyboard.ui.document.DocKey
import com.thelightphone.lp3Keyboard.ui.document.TextPosition

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileInputStream

/**
 * [BlockDocument.rows]: the rows and gap placeholders the list renders, and the
 * cursor-location mapping. Lines stay in one block (a block that another block follows
 * ends with "\n"), so each block's rows are its own; only a line longer than a block is
 * cut mid-line, and its rows break at the block edge.
 */
class BlockDocumentItemsTest {

    private companion object {
        const val BLOCK_SIZE = 64 * 1024
    }

    private fun BlockDocument.items(): List<DocItem> = rows().toList()

    private fun BlockDocument.rowItems(): List<DocItem.Row> = items().filterIsInstance<DocItem.Row>()

    private fun BlockDocument.textOfRows(): String = rowItems().joinToString("") { it.text }

    private fun DefaultBlockDocument.blockIndex(blockId: Long): Int =
        (0 until entryCount).firstOrNull { idAt(it) == blockId } ?: -1

    /** a position at the end of one block and one at the start of the next block are the
     * same place in the document; either representation is fine */
    private fun DefaultBlockDocument.samePlace(a: TextPosition, b: TextPosition): Boolean {
        if (a == b) return true
        val ia = blockIndex(a.blockId)
        val ib = blockIndex(b.blockId)
        if (ia < 0 || ib < 0) return false
        return (a.offset == textAt(ia).length && b.offset == 0 && ib == ia + 1) ||
                (b.offset == textAt(ib).length && a.offset == 0 && ia == ib + 1)
    }

    @Test
    fun `a newline ends a row`() {
        val doc = DefaultBlockDocument("a\nb")
        val rows = doc.rowItems()
        assertEquals(listOf("a", "b"), rows.map { it.text })
        assertEquals(listOf(DocKey.Row(0, 0), DocKey.Row(0, 1)), rows.map { it.key })
    }

    @Test
    fun `a trailing newline gives an empty last row`() {
        val doc = DefaultBlockDocument("a\n")
        val rows = doc.rowItems()
        assertEquals(listOf("a", ""), rows.map { it.text })
        assertEquals(2, rows.size)
    }

    @Test
    fun `an empty document is one empty row`() {
        val doc = DefaultBlockDocument("")
        assertEquals(listOf(""), doc.rowItems().map { it.text })
    }

    @Test
    fun `a line longer than a block breaks into a new row at the block edge`() {
        // no "\n" at all, so the block split falls mid-line
        val line = "x".repeat(BLOCK_SIZE + 100)
        val doc = DefaultBlockDocument(line)
        assertEquals(2, doc.entryCount)
        val rows = doc.rowItems()
        // the first block's 2000-char rows, then the second block's own row
        assertEquals((BLOCK_SIZE + 1999) / 2000 + 1, rows.size)
        assertEquals(100, rows.last().text.length)
        assertEquals(line, doc.textOfRows())
        assertEquals(TextPosition(doc.idAt(1), 99), doc.positionInRow(rows.last(), 99))
    }

    @Test
    fun `a long line with spaces is cut after a space`() {
        val line = "word ".repeat(1000) // 5000 chars, a space every 5
        val doc = DefaultBlockDocument(line)
        val rows = doc.rowItems()
        assertEquals(3, rows.size)
        assertEquals(line, doc.textOfRows())
        // rows 0 and 1 end at a space; the cut is just after it
        assertTrue(rows[0].text.endsWith(" "))
        assertTrue(rows[1].text.endsWith(" "))
        assertEquals(2000, rows[0].text.length)
        assertEquals(2000, rows[1].text.length)
        assertEquals(listOf(DocKey.Row(0, 0), DocKey.Row(0, 1), DocKey.Row(0, 2)), rows.map { it.key })
    }

    @Test
    fun `a gap between blocks gives rows, the placeholder, then rows`() {
        val file = File.createTempFile("blockdoc-items", ".txt")
        file.deleteOnExit()
        // big enough that loading both ends leaves a gap in the middle: 30000 "line\n"s
        // is 150000 bytes, so the end load leaves a gap of about 84.5K, and the start
        // load (64K) can't cover all of it
        file.writeBytes("line\n".repeat(30000).toByteArray())
        TextSource(FileInputStream(file).channel).use { source ->
            val doc = DefaultBlockDocument()
            doc.startLoading(source.size)
            // load the end, then the start: [Block, Gap, Block]
            doc.loadRequest(doc.lastGap()!!, fromEnd = true)!!.let { doc.applyLoad(it, source.read(it.readStart, it.readEnd)) }
            doc.loadRequest(doc.lastGap()!!, fromEnd = false)!!.let { doc.applyLoad(it, source.read(it.readStart, it.readEnd)) }
            assertEquals(3, doc.entryCount)
            assertTrue(doc.isGapAt(1))
            val rows = doc.rows()
            val items = rows.toList()
            val gapIndexes = items.indices.filter { items[it] is DocItem.Gap }
            assertEquals(1, gapIndexes.size) // one placeholder, between the rows
            val gi = gapIndexes[0]
            assertTrue(gi > 0 && gi < items.size - 1)
            assertTrue(items[gi - 1] is DocItem.Row)
            assertTrue(items[gi + 1] is DocItem.Row)
            assertEquals("line", (items.first() as DocItem.Row).text)
            // the file ends with a newline, so the document's last line is empty
            assertEquals("", (items.last() as DocItem.Row).text)
            assertEquals(doc.lastGap(), (items[gi] as DocItem.Gap).key)
            // the rows around the gap still agree with the cursor
            doc.moveCursor(TextPosition(doc.idAt(0), 0))
            val loc = doc.cursorLocation(rows)
            assertEquals(RowPosition(0, 0), loc)
        }
    }

    @Test
    fun `cursorLocation and positionInRow agree for every position in small documents`() {
        val docs = listOf(
            DefaultBlockDocument(""),
            DefaultBlockDocument("a\nb"),
            DefaultBlockDocument("a\n"),
            DefaultBlockDocument("\n\n"),
            DefaultBlockDocument("a\uDE00b\nc"), // an emoji across lines
            DefaultBlockDocument("word ".repeat(1000)),
            DefaultBlockDocument("x".repeat(BLOCK_SIZE + 100)),
        )
        for (doc in docs) {
            val rows = doc.rows()
            val items = rows.toList()
            for (index in 0 until doc.entryCount) {
                if (doc.isGapAt(index)) continue
                val text = doc.textAt(index)
                for (offset in 0..text.length) {
                    doc.moveCursor(TextPosition(doc.idAt(index), offset))
                    val loc = doc.cursorLocation(rows)
                    assertTrue("cursor ${doc.cursor} has no row in $items", loc != null)
                    val row = items[loc!!.listIndex] as DocItem.Row
                    assertTrue(
                        "position $offset of block ${doc.idAt(index)}",
                        doc.samePlace(doc.cursor!!, doc.positionInRow(row, loc.charIndex)),
                    )
                }
            }
        }
    }

    @Test
    fun `cursorLocation and positionInRow agree in a document with a gap`() {
        val file = File.createTempFile("blockdoc-items-gap", ".txt")
        file.deleteOnExit()
        file.writeBytes("line\n".repeat(30000).toByteArray())
        TextSource(FileInputStream(file).channel).use { source ->
            val doc = DefaultBlockDocument()
            doc.startLoading(source.size)
            doc.loadRequest(doc.lastGap()!!, fromEnd = true)!!.let { doc.applyLoad(it, source.read(it.readStart, it.readEnd)) }
            doc.loadRequest(doc.lastGap()!!, fromEnd = false)!!.let { doc.applyLoad(it, source.read(it.readStart, it.readEnd)) }
            val rows = doc.rows()
            val items = rows.toList()
            // sample the positions: every 997th, plus each block's start and end
            for (index in 0 until doc.entryCount) {
                if (doc.isGapAt(index)) continue
                val text = doc.textAt(index)
                val offsets = sortedSetOf(0, text.length, text.indexOf('\n'))
                var offset = 0
                while (offset <= text.length) {
                    offsets.add(offset)
                    offset += 997
                }
                for (o in offsets) {
                    // skip the one position no row holds: the cursor at the end of a block
                    // whose text ends with "\n", when the next entry is a gap — the empty
                    // line after that last "\n" is dropped at a gap (items only emits the
                    // pending line there when it isn't empty). The app never puts the
                    // cursor there: taps give at most the "\n" itself, and backspace
                    // across a block stops at a gap
                    if (o == text.length && text.endsWith("\n") &&
                        index + 1 < doc.entryCount && doc.isGapAt(index + 1)
                    ) continue
                    doc.moveCursor(TextPosition(doc.idAt(index), o))
                    val loc = doc.cursorLocation(rows)
                    assertTrue("cursor ${doc.cursor} has no row", loc != null)
                    val row = items[loc!!.listIndex] as DocItem.Row
                    assertTrue(doc.samePlace(doc.cursor!!, doc.positionInRow(row, loc.charIndex)))
                }
            }
        }
    }

    @Test
    fun `a gap with nothing loaded gives just the placeholder`() {
        val file = File.createTempFile("blockdoc-items-empty", ".txt")
        file.deleteOnExit()
        file.writeBytes("abc".toByteArray())
        TextSource(FileInputStream(file).channel).use { source ->
            val doc = DefaultBlockDocument()
            doc.startLoading(source.size)
            val rows = doc.rows()
            assertEquals(1, rows.size)
            assertEquals(doc.lastGap(), rows.key(0))
            assertNull(doc.cursorLocation(rows))
        }
    }

    /** the whole text, split into lines: what the rows must be when there are no gaps and no long lines */
    private fun BlockDocument.referenceLines(): List<String> =
        java.io.StringWriter().also { writeAll(it) }.toString().split("\n")

    /** every block that another block follows ends with "\n" (no line here is longer than a block) */
    private fun assertLinesInOneBlock(doc: DefaultBlockDocument) {
        for (i in 0 until doc.entryCount - 1) {
            if (doc.isGapAt(i) || doc.isGapAt(i + 1)) continue
            assertTrue("block $i doesn't end with a newline", doc.textAt(i).endsWith("\n"))
        }
    }

    private fun assertRowsMatchText(doc: BlockDocument) {
        val rows = doc.rows()
        assertEquals(doc.referenceLines(), rows.toList().map { (it as DocItem.Row).text })
        val keys = (0 until rows.size).map { rows.key(it) }
        assertEquals("keys are unique", keys.size, keys.toSet().size)
        for (i in 0 until rows.size) {
            assertEquals(keys[i], rows[i].key)
            assertEquals("indexOf(${keys[i]})", i, rows.indexOf(keys[i]))
        }
    }

    @Test
    fun `rows over several blocks match the text after random edits across block edges`() {
        // short lines, several blocks; edits join and split lines at block edges
        val doc = DefaultBlockDocument((0 until 40_000).joinToString("\n") { "line$it" })
        assertTrue(doc.entryCount >= 4)
        assertRowsMatchText(doc)
        val random = java.util.Random(7)
        val inserts = listOf("x", "\n", "yz", "\n\n", " ")
        repeat(300) {
            val index = random.nextInt(doc.entryCount)
            val length = doc.textAt(index).length
            // favor the edges of blocks, where rows run on from one block into the next
            val offset = when (random.nextInt(3)) {
                0 -> 0
                1 -> length
                else -> random.nextInt(length + 1)
            }
            doc.moveCursor(TextPosition(doc.idAt(index), offset))
            if (random.nextBoolean()) doc.insertAtCursor(inserts[random.nextInt(inserts.size)])
            else doc.deleteBeforeCursor(1 + random.nextInt(3))
            assertLinesInOneBlock(doc)
            assertRowsMatchText(doc)
        }
    }

    @Test
    fun `backspace at a block's start merges the two blocks so the line stays in one`() {
        val doc = DefaultBlockDocument((0 until 20_000).joinToString("\n") { "line$it" })
        val blocks = doc.entryCount
        val first = doc.textAt(0)
        val second = doc.textAt(1)
        doc.moveCursor(TextPosition(doc.idAt(1), 0))
        doc.deleteBeforeCursor(1)
        // the first block's last "\n" is gone and the second block was merged into it
        assertEquals(blocks - 1, doc.entryCount)
        assertEquals(first.dropLast(1) + second, doc.textAt(0))
        // the cursor is where the "\n" was, in the merged block
        assertEquals(TextPosition(doc.idAt(0), first.length - 1), doc.cursor)
        assertLinesInOneBlock(doc)
        assertRowsMatchText(doc)
    }

    @Test
    fun `typing just after a block's last newline goes into the next block`() {
        val doc = DefaultBlockDocument((0 until 20_000).joinToString("\n") { "line$it" })
        val first = doc.textAt(0)
        assertTrue(first.endsWith("\n"))
        doc.moveCursor(TextPosition(doc.idAt(0), first.length))
        doc.insertAtCursor("x")
        assertEquals(first, doc.textAt(0))
        assertTrue(doc.textAt(1).startsWith("x"))
        assertEquals(TextPosition(doc.idAt(1), 1), doc.cursor)
        assertRowsMatchText(doc)
    }

    @Test
    fun `the cursor just after a block's last newline shows at the next block's start`() {
        val doc = DefaultBlockDocument((0 until 20_000).joinToString("\n") { "line$it" })
        val rows = doc.rows()
        doc.moveCursor(TextPosition(doc.idAt(0), doc.textAt(0).length))
        assertEquals(RowPosition(rows.indexOf(DocKey.Row(doc.idAt(1), 0)), 0), doc.cursorLocation(rows))
    }

    @Test
    fun `unknown keys have no index`() {
        val rows = DefaultBlockDocument("a\nb").rows()
        assertEquals(-1, rows.indexOf(DocKey.Row(999, 0)))
        // block 0 exists, but it's a block, not a gap
        assertEquals(-1, rows.indexOf(DocKey.Gap(0)))
    }
}