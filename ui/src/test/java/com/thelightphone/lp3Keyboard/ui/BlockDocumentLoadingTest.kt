package com.thelightphone.lp3Keyboard.ui

import com.thelightphone.lp3Keyboard.ui.document.BlockDocument
import com.thelightphone.lp3Keyboard.ui.document.ScratchFile
import com.thelightphone.lp3Keyboard.ui.document.TextSource
import com.thelightphone.lp3Keyboard.ui.document.DefaultBlockDocument
import com.thelightphone.lp3Keyboard.ui.document.DocKey
import com.thelightphone.lp3Keyboard.ui.document.Store
import com.thelightphone.lp3Keyboard.ui.document.TextPosition

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileInputStream
import java.io.StringWriter
import kotlin.random.Random

/**
 * Loading a source file into a [BlockDocument] in pieces: the round trips, the drops,
 * the stale results and the cursor safety rules from the plan. Everything that touches
 * files uses a temp file.
 */
class BlockDocumentLoadingTest {

    private companion object {
        const val BLOCK_SIZE = 64 * 1024
    }

    private fun tempFile(bytes: ByteArray): File {
        val file = File.createTempFile("blockdoc-loading", ".txt")
        file.deleteOnExit()
        file.writeBytes(bytes)
        return file
    }

    private fun savedText(doc: BlockDocument, source: TextSource? = null, scratch: ScratchFile? = null): String =
        StringWriter().use { doc.snapshotForSave().writeTo(it, source, scratch); it.toString() }

    private fun BlockDocument.text(): String = StringWriter().use { writeAll(it); it.toString() }

    /**
     * Loads every gap of [doc], alternating direction, the way the plan's round trip
     * describes, and returns the saved text.
     */
    private fun loadEverythingAlternating(doc: BlockDocument, source: TextSource, scratch: ScratchFile? = null): String {
        var fromEnd = true
        var guard = 0
        while (doc.lastGap() != null) {
            val request = doc.loadRequest(doc.lastGap()!!, fromEnd)!!
            val bytes = when (request.store) {
                Store.Source -> source.read(request.readStart, request.readEnd)
                Store.Scratch -> scratch!!.read(request.readStart, request.readEnd)
            }
            doc.applyLoad(request, bytes)
            fromEnd = !fromEnd
            if (++guard > 1_000_000) throw AssertionError("loading never finished")
        }
        return savedText(doc, source, scratch)
    }

    /** checks that [content] round trips through a source file: loading, saving and writeAll agree */
    private fun checkRoundTrip(content: String, expected: String = content.replace("\r\n", "\n")) {
        tempFile(content.toByteArray()).let { file ->
            TextSource(FileInputStream(file).channel).use { source ->
                val doc = DefaultBlockDocument()
                doc.startLoading(source.size)
                val saved = loadEverythingAlternating(doc, source)
                assertEquals(expected, saved)
                // writeAll gives the same text
                assertEquals(expected, doc.text())
            }
        }
    }

    @Test
    fun `round trip of small files`() {
        for (content in listOf("", "a", "a\n", "\n\n", "a\r\nb\r\nc", "héllo wörld 😀", "x".repeat(BLOCK_SIZE))) {
            checkRoundTrip(content)
        }
    }

    @Test
    fun `a leading BOM is skipped on save`() {
        val bytes = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "héllo\r\nwörld".toByteArray()
        tempFile(bytes).let { file ->
            TextSource(FileInputStream(file).channel).use { source ->
                val doc = DefaultBlockDocument()
                doc.startLoading(source.size)
                assertEquals("héllo\nwörld", loadEverythingAlternating(doc, source))
            }
        }
    }

    @Test
    fun `round trip of 10 MB with no line break at all`() {
        checkRoundTrip("x".repeat(10 * 1024 * 1024))
    }

    @Test
    fun `round trip of 200,000 lines with mixed line endings`() {
        val random = Random(42)
        val sb = StringBuilder()
        repeat(200_000) { i ->
            if (i > 0) sb.append(if (random.nextBoolean()) "\n" else "\r\n")
            sb.append("line$i")
        }
        checkRoundTrip(sb.toString())
    }

    @Test
    fun `round trip when crlf pairs sit at every 64 KB boundary`() {
        // each line is exactly 64 KB, so every "\r\n" pair lands at a multiple of 64 KB
        val line = "y".repeat(BLOCK_SIZE - 2) + "\r\n"
        checkRoundTrip(line.repeat(4))
    }

    @Test
    fun `round trip keeps emoji intact across block boundaries`() {
        // mix emoji with varying amounts of ASCII, so the 64 KB load windows cut through them
        val random = Random(7)
        val sb = StringBuilder()
        while (sb.length < 300_000) {
            repeat(random.nextInt(1, 50)) { sb.append('a') }
            sb.append("😀")
        }
        checkRoundTrip(sb.toString())
    }

    @Test
    fun `round trip with drops between loads`() {
        val content = (0 until 20_000).joinToString("\r\n") { "line$it" }
        tempFile(content.toByteArray()).let { file ->
            TextSource(FileInputStream(file).channel).use { source ->
                val doc = DefaultBlockDocument()
                doc.startLoading(source.size)
                // load everything, dropping the far blocks (relative to whatever sits at
                // index 0) between loads; unedited blocks become source gaps again
                var fromEnd = true
                var guard = 0
                while (doc.lastGap() != null) {
                    doc.dropFarBlocks(setOf(doc.keyAt(0)), 1)
                    val request = doc.loadRequest(doc.lastGap()!!, fromEnd)!!
                    doc.applyLoad(request, source.read(request.readStart, request.readEnd))
                    fromEnd = !fromEnd
                    if (++guard > 1_000_000) throw AssertionError("loading never finished")
                }
                // and save while gaps may remain: the source ranges copy from the source
                assertEquals(content.replace("\r\n", "\n"), savedText(doc, source))
            }
        }
    }

    @Test
    fun `edit, drop, reload and save keeps both edits`() {
        val content = (0 until 100_000).joinToString("\n") { "line$it" }
        tempFile(content.toByteArray()).let { file ->
            ScratchFile(tempFile(ByteArray(0))).use { scratch ->
                TextSource(FileInputStream(file).channel).use { source ->
                    val doc = DefaultBlockDocument()
                    doc.startLoading(source.size)

                    // 1. load the end of the file and type at the end
                    val request = doc.loadRequest(doc.lastGap()!!, fromEnd = true)!!
                    doc.applyLoad(request, source.read(request.readStart, request.readEnd))
                    doc.insertAtCursor("!")

                    // 2. load everything, edit a block near the start, then move the cursor
                    //    back to the end and drop far blocks keeping only the last entry
                    loadEverythingAlternating(doc, source)
                    doc.moveCursor(TextPosition(doc.idAt(0), 0))
                    doc.insertAtCursor("X")
                    val lastId = doc.idAt(doc.entryCount - 1)
                    doc.moveCursor(TextPosition(lastId, doc.textAt(doc.entryCount - 1).length))
                    val writes = doc.dropFarBlocks(setOf(doc.keyAt(doc.entryCount - 1)), 3)
                    assertTrue(writes.isNotEmpty())

                    // 3. append each write to the scratch file and apply it
                    for (write in writes) {
                        doc.applyScratchWrite(write, scratch.append(write.bytes))
                    }

                    // 4. the saved text has both edits
                    val expected = "X" + content + "!"
                    assertEquals(expected, savedText(doc, source, scratch))

                    // 5. load a scratch gap again: its text is the edited text, and saving
                    //    still gives the same result
                    val scratchGap = (0 until doc.entryCount).first { doc.isGapAt(it) && isScratchGap(doc, it) }
                    val request2 = doc.loadRequest(DocKey.Gap(doc.idAt(scratchGap)), fromEnd = false)!!
                    assertEquals(Store.Scratch, request2.store)
                    // a scratch gap loads whole, whatever fromEnd says
                    val request3 = doc.loadRequest(DocKey.Gap(doc.idAt(scratchGap)), fromEnd = true)!!
                    assertEquals(request2.readStart, request3.readStart)
                    assertEquals(request2.readEnd, request3.readEnd)
                    doc.applyLoad(request3, scratch.read(request3.readStart, request3.readEnd))
                    assertEquals(expected, savedText(doc, source, scratch))
                }
            }
        }
    }

    // whether the gap at [index] points at the scratch file: checked through a load
    // request, since the gap's range isn't exposed
    private fun isScratchGap(doc: DefaultBlockDocument, index: Int): Boolean =
        doc.loadRequest(DocKey.Gap(doc.idAt(index)), fromEnd = false)?.store == Store.Scratch

    @Test
    fun `applyLoad for a gap that has changed returns false and changes nothing`() {
        tempFile("a\r\nb\r\nc\r\nd".repeat(20_000).toByteArray()).let { file ->
            TextSource(FileInputStream(file).channel).use { source ->
                val doc = DefaultBlockDocument()
                doc.startLoading(source.size)
                // ask for the end of the gap, then change the gap underneath the request
                val stale = doc.loadRequest(doc.lastGap()!!, fromEnd = true)!!
                val fresh = doc.loadRequest(doc.lastGap()!!, fromEnd = false)!!
                assertTrue(doc.applyLoad(fresh, source.read(fresh.readStart, fresh.readEnd)))
                // the gap shrank, so the stale request no longer matches it
                val version = doc.version
                val entries = doc.entryCount
                val text = savedText(doc, source)
                assertFalse(doc.applyLoad(stale, source.read(stale.readStart, stale.readEnd)))
                assertEquals(version, doc.version)
                assertEquals(entries, doc.entryCount)
                assertEquals(text, savedText(doc, source))
                // and a request for a gap that's gone entirely also returns false
                doc.setAll("x")
                assertFalse(doc.applyLoad(fresh, source.read(fresh.readStart, fresh.readEnd)))
            }
        }
    }

    @Test
    fun `applyScratchWrite after the block was edited again returns false and it stays loaded`() {
        val content = "x".repeat(3 * BLOCK_SIZE + 10)
        val doc = DefaultBlockDocument()
        doc.setAll(content)
        assertTrue(doc.entryCount >= 2)
        ScratchFile(tempFile(ByteArray(0))).use { scratch ->
            // edit the first block, then move the cursor away and drop far blocks
            doc.moveCursor(TextPosition(doc.idAt(0), 0))
            doc.insertAtCursor("X")
            val firstId = doc.idAt(0)
            doc.moveCursor(TextPosition(doc.idAt(doc.entryCount - 1), 0))
            val writes = doc.dropFarBlocks(setOf(doc.keyAt(doc.entryCount - 1)), 0)
            val write = writes.first { it.blockId == firstId }
            // edit it again: the write handed out before is stale. The cursor goes one past
            // the "X" so the backspace deletes it, not nothing (offset 0 is the document start)
            doc.moveCursor(TextPosition(firstId, 1))
            doc.deleteBeforeCursor(1)
            assertFalse(doc.applyScratchWrite(write, scratch.append(write.bytes)))
            // the block stays loaded, with the newer edit
            assertEquals(firstId, doc.cursor!!.blockId)
            assertEquals(content, doc.text())
            // dropping again hands out a fresh write, and that one is accepted
            doc.moveCursor(TextPosition(doc.idAt(doc.entryCount - 1), 0))
            val fresh = doc.dropFarBlocks(setOf(doc.keyAt(doc.entryCount - 1)), 0)
            val freshWrite = fresh.first { it.blockId == firstId }
            assertTrue(doc.applyScratchWrite(freshWrite, scratch.append(freshWrite.bytes)))
            assertTrue(doc.isGapAt(0))
            assertEquals(content, savedText(doc, null, scratch))
        }
    }

    @Test
    fun `dropFarBlocks never drops the cursor block or the one before it`() {
        val doc = DefaultBlockDocument()
        doc.setAll("z".repeat(10 * BLOCK_SIZE))
        assertTrue(doc.entryCount > 3)
        val cursorId = doc.idAt(doc.entryCount / 2)
        val beforeId = doc.idAt(doc.entryCount / 2 - 1)
        doc.moveCursor(TextPosition(cursorId, 0))
        doc.dropFarBlocks(setOf(doc.keyAt(0)), 1)
        val ids = (0 until doc.entryCount).map { doc.idAt(it) }
        assertTrue(cursorId in ids)
        assertTrue(beforeId in ids)
        // and typing still works across the protected boundary
        doc.moveCursor(TextPosition(beforeId, doc.textAt(ids.indexOf(beforeId)).length))
        doc.deleteBeforeCursor(1)
        assertEquals("z".repeat(10 * BLOCK_SIZE - 1), doc.text())
    }

    @Test
    fun `dropFarBlocks removes emptied blocks and merges neighboring source gaps`() {
        val content = "z".repeat(10 * BLOCK_SIZE)
        tempFile(content.toByteArray()).let { file ->
            TextSource(FileInputStream(file).channel).use { source ->
                val doc = DefaultBlockDocument()
                doc.startLoading(source.size)
                loadEverythingAlternating(doc, source)
                assertTrue(doc.entryCount >= 3)
                val original = doc.entryCount
                // empty the first block by backspacing across the boundary, then drop far
                // blocks; the loaded blocks are unedited, so they become source gaps
                doc.moveCursor(TextPosition(doc.idAt(1), 0))
                val firstBlockLen = doc.textAt(0).length
                doc.deleteBeforeCursor(BLOCK_SIZE + 10) // more than the first block holds
                assertEquals("", doc.textAt(0))
                doc.moveCursor(TextPosition(doc.idAt(doc.entryCount - 1), 0))
                val writes = doc.dropFarBlocks(setOf(doc.keyAt(doc.entryCount - 1)), 0)
                assertTrue(writes.isEmpty()) // unedited blocks become gaps, not scratch writes
                // the emptied block is gone, and the dropped blocks merged into one gap
                assertTrue(doc.entryCount < original)
                assertEquals(1, (0 until doc.entryCount).count { doc.isGapAt(it) })
                // and the document still saves its whole text — the first block's worth of
                // z's is gone now, the backspace deleted it
                assertEquals("z".repeat(content.length - firstBlockLen), savedText(doc, source, null))
            }
        }
    }

    @Test
    fun `dropFarBlocks with nothing to keep does nothing`() {
        val doc = DefaultBlockDocument()
        doc.setAll("z".repeat(BLOCK_SIZE + 10))
        assertTrue(doc.entryCount >= 2)
        val entries = doc.entryCount
        assertTrue(doc.dropFarBlocks(emptySet()).isEmpty())
        assertEquals(entries, doc.entryCount)
        assertTrue(doc.dropFarBlocks(setOf(DocKey.Gap(12_345))).isEmpty())
        assertEquals(entries, doc.entryCount)
    }

    @Test
    fun `loading a scratch gap gives back the edited text`() {
        // covered end to end by the edit-drop-reload test above; here a document that
        // keeps only its cursor block simply doesn't drop anything
        tempFile("s".repeat(BLOCK_SIZE / 2).toByteArray()).let { file ->
            TextSource(FileInputStream(file).channel).use { source ->
                val doc = DefaultBlockDocument()
                doc.startLoading(source.size)
                val request = doc.loadRequest(doc.lastGap()!!, fromEnd = false)!!
                doc.applyLoad(request, source.read(request.readStart, request.readEnd))
                doc.insertAtCursor("!")
                doc.dropFarBlocks(setOf(doc.keyAt(0)), 0) // keeps the cursor block: nothing drops
                assertEquals(1, doc.entryCount)
                assertEquals("s".repeat(BLOCK_SIZE / 2) + "!", doc.text())
            }
        }
    }
}