package com.thelightphone.lp3Keyboard.ui

import com.thelightphone.lp3Keyboard.ui.document.BlockDocument
import com.thelightphone.lp3Keyboard.ui.document.ScratchFile
import com.thelightphone.lp3Keyboard.ui.document.TextSource
import com.thelightphone.lp3Keyboard.ui.document.BlockPager
import com.thelightphone.lp3Keyboard.ui.document.DefaultBlockDocument
import com.thelightphone.lp3Keyboard.ui.document.DocKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileInputStream
import java.io.StringWriter

/**
 * [BlockPager] against temp files. IO and main are two test dispatchers on separate schedulers,
 * so a test can let a read finish without applying it yet: [runIo] runs only the reads and
 * appends, [runMain] only what's applied to the document.
 */
class BlockPagerTest {

    private companion object {
        const val BLOCK_SIZE = 64 * 1024
    }

    private val ioScheduler = TestCoroutineScheduler()
    private val mainScheduler = TestCoroutineScheduler()
    private val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(mainScheduler))

    private val opened = mutableListOf<AutoCloseable>()

    @After
    fun tearDown() {
        scope.cancel()
        opened.asReversed().forEach { runCatching { it.close() } }
    }

    private fun runIo() = ioScheduler.advanceUntilIdle()
    private fun runMain() = mainScheduler.advanceUntilIdle()
    private fun runAll() {
        runIo()
        runMain()
    }

    private fun tempFile(prefix: String) = File.createTempFile(prefix, ".txt").apply { deleteOnExit() }

    private fun scratch() = ScratchFile(tempFile("blockpager-scratch")).also { opened += it }

    private fun source(text: String): TextSource {
        val file = tempFile("blockpager-source").apply { writeText(text) }
        return TextSource(FileInputStream(file).channel).also { opened += it }
    }

    /** several blocks' worth of short lines, so the document can split it at line breaks */
    private fun lines(blocks: Int) = (0 until blocks * BLOCK_SIZE / 10).joinToString("") { "line %04d\n".format(it % 10_000) }

    private fun BlockDocument.text(): String = StringWriter().use { writeAll(it); it.toString() }

    private fun pager(doc: BlockDocument, io: kotlinx.coroutines.CoroutineDispatcher = StandardTestDispatcher(ioScheduler)) =
        BlockPager(doc, scope, io, StandardTestDispatcher(mainScheduler), scratch())

    /** a document that's one source gap over [text], and a pager reading it */
    private fun loading(text: String): Pair<DefaultBlockDocument, BlockPager> {
        val doc = DefaultBlockDocument()
        val src = source(text)
        doc.startLoading(src.size)
        return doc to pager(doc).apply { source = src }
    }

    @Test
    fun `a load reads on io and only changes the document on main`() {
        val (doc, pager) = loading(lines(3))
        pager.load(doc.lastGap()!!, fromEnd = true)
        runIo()
        // read, not applied yet
        assertEquals(1, doc.entryCount)
        assertTrue(doc.isGapAt(0))
        runMain()
        // the end of the file is loaded, the rest is still a gap above it
        assertEquals(2, doc.entryCount)
        assertTrue(doc.isGapAt(0))
        assertFalse(doc.isGapAt(1))
    }

    @Test
    fun `a gap can load again once its load has landed`() {
        val (doc, pager) = loading(lines(3))
        val gap = doc.lastGap()!!
        pager.load(gap, fromEnd = true)
        runAll()
        // the same gap, shrunk: no longer in flight, so it loads its next piece
        assertEquals(gap, doc.lastGap())
        pager.load(gap, fromEnd = true)
        runAll()
        assertEquals(3, doc.entryCount)
    }

    @Test
    fun `closing the pager drops a read that hasn't been applied yet`() {
        val (doc, pager) = loading(lines(3))
        pager.load(doc.lastGap()!!, fromEnd = true)
        runIo()
        pager.close()
        runMain()
        assertEquals(1, doc.entryCount)
        assertTrue(doc.isGapAt(0))
    }

    @Test
    fun `loading a gap that's gone does nothing`() {
        val (doc, pager) = loading(lines(1))
        pager.load(DocKey.Gap(12_345), fromEnd = true)
        runAll()
        assertEquals(1, doc.entryCount)
        assertTrue(doc.isGapAt(0))
    }

    @Test
    fun `edited blocks dropped far away go to scratch and load back unchanged`() {
        // typed text, not from a file: every block is edited, so a drop has to append it
        val doc = DefaultBlockDocument(lines(5))
        val pager = pager(doc)
        val before = doc.text()
        assertTrue(doc.entryCount >= 4)
        // keep only the last block in view: the cursor's block and the one before it stay
        pager.dropFar(setOf(doc.keyAt(doc.entryCount - 1)), distance = 0)
        runAll()
        assertTrue((0 until doc.entryCount).any { doc.isGapAt(it) })
        var guard = 0
        while (doc.lastGap() != null) {
            pager.load(doc.lastGap()!!, fromEnd = true)
            runAll()
            if (++guard > 100) throw AssertionError("loading never finished")
        }
        assertEquals(before, doc.text())
    }

    @Test
    fun `loadNow applies the first block before it returns`() {
        val doc = DefaultBlockDocument()
        val src = source(lines(3))
        doc.startLoading(src.size)
        // a real IO dispatcher: loadNow blocks this thread until the read is back
        val pager = pager(doc, io = Dispatchers.IO).apply { source = src }
        assertTrue(pager.loadNow(doc.lastGap()!!, fromEnd = true, timeoutMs = 5_000))
        assertEquals(2, doc.entryCount)
        assertNotNull(doc.cursor)
    }
}
