package com.thelightphone.lp3Keyboard.ui.document

import androidx.collection.MutableIntList
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.thelightphone.lp3Keyboard.ui.countCodePoints
import com.thelightphone.lp3Keyboard.ui.document.DefaultBlockDocument.Companion.BLOCK_SIZE
import com.thelightphone.lp3Keyboard.ui.isInsideSurrogatePair
import java.io.Writer
import java.nio.charset.StandardCharsets

class DefaultBlockDocument(initialText: String = "") : BlockDocument {

    private companion object {
        /** the size a block aims for: chars for blocks in memory, bytes for load windows */
        const val BLOCK_SIZE = 64 * 1024
    }


    private val entries = mutableListOf<Entry>()

    /** never reset, so a request from an earlier session can't match a new gap */
    private var nextId = 0L

    /** Compose state for these, so moving the cursor redraws it without rebuilding the items */
    private var cursorBlock by mutableStateOf<Entry.Block?>(null)
    private var cursorOffset by mutableIntStateOf(0)

    override var version by mutableLongStateOf(0L)
        private set

    init {
        // ensure a fresh document is ready to type into; "" gives one empty block with the cursor in it
        setAll(initialText)
    }

    override val cursor: TextPosition?
        get() = cursorBlock?.let { TextPosition(it.id, cursorOffset) }

    override fun moveCursor(position: TextPosition) {
        val block = entries.firstOrNull { it is Entry.Block && it.id == position.blockId } as? Entry.Block ?: return
        var offset = position.offset.coerceIn(0, block.text.length)
        // never sit between the two halves of a surrogate pair
        if (block.text.isInsideSurrogatePair(offset)) offset++
        cursorBlock = block
        cursorOffset = offset
    }

    override fun replace(at: TextPosition, expected: String, replacement: String): Boolean {
        require('\n' !in expected && '\n' !in replacement) { "a replacement can't span lines" }
        val block = entries.firstOrNull { it is Entry.Block && it.id == at.blockId } as? Entry.Block ?: return false
        val end = at.offset + expected.length
        if (at.offset < 0 || end > block.text.length) return false
        if (!block.text.regionMatches(at.offset, expected, 0, expected.length)) return false
        block.delete(at.offset, end)
        block.insert(at.offset, replacement)
        cursorBlock = block
        cursorOffset = at.offset + replacement.length
        version++
        splitIfTooLong(block)
        return true
    }

    override fun startLoading(sourceSize: Long) {
        entries.clear()
        cursorBlock = null
        cursorOffset = 0
        if (sourceSize > 0) {
            entries.add(Entry.Gap(nextId++, ByteRange(Store.Source, 0, sourceSize)))
        } else {
            val block = Entry.Block(nextId++, "", null)
            entries.add(block)
            cursorBlock = block
            cursorOffset = 0
        }
        version++
    }

    override fun loadRequest(key: DocKey.Gap, fromEnd: Boolean): BlockDocument.LoadRequest? {
        val gap = entries.filterIsInstance<Entry.Gap>().firstOrNull { it.id == key.gapId } ?: return null
        val readStart: Long
        val readEnd: Long
        if (gap.range.store == Store.Scratch) {
            // a scratch gap is always one whole former block, so it's loaded whole
            readStart = gap.range.start
            readEnd = gap.range.end
        } else if (fromEnd) {
            readStart = maxOf(gap.range.start, gap.range.end - BLOCK_SIZE)
            readEnd = gap.range.end
        } else {
            readStart = gap.range.start
            readEnd = minOf(gap.range.end, gap.range.start + BLOCK_SIZE)
        }
        return BlockDocument.LoadRequest(key, gap.range.store, gap.range.start, gap.range.end, readStart, readEnd, fromEnd)
    }

    override fun applyLoad(request: BlockDocument.LoadRequest, bytes: ByteArray): Boolean {
        // ids are unique across blocks and gaps, so the id alone finds the entry
        val at = entries.indexOfFirst { it.id == request.gap.gapId }
        val gap = entries.getOrNull(at) as? Entry.Gap ?: return false
        if (gap.range != ByteRange(request.store, request.gapStart, request.gapEnd)) {
            return false // stale: the gap is no longer the range the request was made for
        }
        val newBlock: Entry.Block
        when (request.store) {
            Store.Scratch -> {
                // scratch content is already final text, decode it as-is
                newBlock = Entry.Block(
                    nextId++,
                    String(bytes, StandardCharsets.UTF_8),
                    ByteRange(Store.Scratch, request.gapStart, request.gapEnd),
                )
                entries[at] = newBlock
            }

            Store.Source -> {
                val s = request.gapStart
                val e = request.gapEnd
                when {
                    request.readStart == s && request.readEnd == e -> {
                        // the read covers the whole gap, which becomes one block
                        val source = decodeSource(bytes, 0, bytes.size, s)
                        newBlock = Entry.Block(nextId++, source, ByteRange(Store.Source, s, e))
                        entries[at] = newBlock
                    }

                    request.fromEnd -> {
                        // read [r, e): the block is the part from the first line break to the end,
                        // and the gap shrinks to what's left below it
                        val c = cutAfterFirstNewline(bytes, request.readStart)
                        newBlock = Entry.Block(
                            nextId++,
                            decodeSource(bytes, (c - request.readStart).toInt(), bytes.size, c),
                            ByteRange(Store.Source, c, e),
                        )
                        gap.range = ByteRange(Store.Source, s, c)
                        entries.add(at + 1, newBlock)
                    }

                    else -> {
                        // read [s, r): the block is the part from the start of the gap to the
                        // last line break in it, and the gap keeps what's left above it
                        val c = cutAfterLastNewline(bytes, request.readStart)
                        newBlock = Entry.Block(
                            nextId++,
                            decodeSource(bytes, 0, (c - request.readStart).toInt(), s),
                            ByteRange(Store.Source, s, c),
                        )
                        gap.range = ByteRange(Store.Source, c, e)
                        entries.add(at, newBlock)
                    }
                }
            }
        }
        if (cursorBlock == null) {
            // first load of a session puts the cursor at the end of the document
            cursorBlock = newBlock
            cursorOffset = newBlock.text.length
        }
        version++
        return true
    }

    override fun lastGap(): DocKey.Gap? {
        for (i in entries.indices.reversed()) {
            val entry = entries[i]
            if (entry is Entry.Gap) return DocKey.Gap(entry.id)
        }
        return null
    }

    override fun gapBeforeCursor(): DocKey.Gap? {
        val block = cursorBlock ?: return null
        val at = entries.indexOf(block)
        return if (at > 0) (entries[at - 1] as? Entry.Gap)?.let { DocKey.Gap(it.id) } else null
    }

    override fun dropFarBlocks(keep: Set<DocKey>, distance: Int): List<BlockDocument.ScratchWrite> {
        val writes = mutableListOf<BlockDocument.ScratchWrite>()
        if (entries.isEmpty() || keep.isEmpty()) return writes
        // many rows of one block are on screen at once: their entry, once
        val keepIds = keep.mapTo(HashSet()) { key ->
            when (key) {
                is DocKey.Row -> key.blockId
                is DocKey.Gap -> key.gapId
            }
        }
        val kept = entries.indices.filter { entries[it].id in keepIds }
        if (kept.isEmpty()) return writes
        val lo = kept.first() - distance
        val hi = kept.last() + distance
        val protectedAt = cursorBlock?.let { block ->
            val at = entries.indexOf(block)
            listOf(at, at - 1)
        } ?: emptyList()

        var changed = false
        // walk backwards so removals don't shift the indices still to visit
        for (i in entries.indices.reversed()) {
            val entry = entries[i]
            if (entry !is Entry.Block || (i in lo..hi) || i in protectedAt) continue
            changed = true
            val origin = entry.origin
            when {
                entry.text.isEmpty() -> entries.removeAt(i)
                origin != null -> entries[i] = Entry.Gap(nextId++, origin)
                else -> entry.takeScratchWrite()?.let(writes::add)
            }
        }
        if (changed) {
            version++
            mergeSourceGaps()
        }
        return writes
    }

    override fun applyScratchWrite(write: BlockDocument.ScratchWrite, start: Long): Boolean {
        val at = entries.indexOfFirst { it is Entry.Block && it.id == write.blockId }
        if (at < 0) return false
        val block = entries[at] as Entry.Block
        if (block.editCount != write.editCount) return false // edited again since the write was handed out
        if (isProtected(at)) return false
        entries[at] = Entry.Gap(nextId++, ByteRange(Store.Scratch, start, start + write.bytes.size))
        version++
        mergeSourceGaps()
        return true
    }

    override fun snapshotForSave(): SaveSnapshot = SaveSnapshot(
        entries.map { entry ->
            when (entry) {
                is Entry.Block -> SaveSnapshot.Part.Block(entry.text.toString())
                is Entry.Gap -> SaveSnapshot.Part.Gap(entry.range)
            }
        }
    )

    override fun rows(): DocRows = DefaultDocRows(
        entries.mapIndexed { k, entry ->
            when (entry) {
                is Entry.Gap -> DefaultDocRows.Entry.Gap(entry.id)
                is Entry.Block -> {
                    val cache = entry.rowCache()
                    // the empty row after a block's last "\n" is the start of the next entry's
                    // text, so only the document's last block shows it
                    val lastRowEmpty = cache.rowStarts.last() == cache.text.length
                    val count = cache.rowStarts.size - if (lastRowEmpty && k < entries.lastIndex) 1 else 0
                    DefaultDocRows.Entry.Block(entry.id, cache.text, cache.rowStarts, count)
                }
            }
        }
    )

    override fun positionInRow(row: DocItem.Row, index: Int): TextPosition = TextPosition(row.key.blockId, row.start + index)

    override fun cursorLocation(rows: DocRows): RowPosition? {
        val block = cursorBlock ?: return null
        return rows.locate(block.id, cursorOffset)
    }

    override fun insertAtCursor(text: String) {
        var block = cursorBlock ?: return
        if (text.isEmpty()) return
        // just after a block's last "\n" is the same place as the start of the next block.
        // insert there, so the line being typed stays in one block (see "lines stay in one
        // block" in the interface docs)
        val next = entries.getOrNull(entries.indexOf(block) + 1)
        if (cursorOffset == block.text.length && block.endsWithNewline() && next is Entry.Block) {
            block = next
            cursorBlock = next
            cursorOffset = 0
        }
        block.insert(cursorOffset, text)
        cursorOffset += text.length
        version++
        splitIfTooLong(block)
    }

    override fun deleteBeforeCursor(count: Int) {
        var block = cursorBlock ?: return
        var remaining = count
        while (remaining > 0) {
            val text = block.text
            if (cursorOffset > 0) {
                // one code point: a surrogate pair is one code point, not two
                val n = Character.charCount(Character.codePointBefore(text, cursorOffset))
                // removing a block's last "\n" joins its last line with the next block's first
                val joinsNext = cursorOffset == text.length && text[cursorOffset - 1] == '\n'
                block.delete(cursorOffset - n, cursorOffset)
                cursorOffset -= n
                remaining--
                version++
                if (joinsNext) {
                    mergeNextInto(block)
                    // a merge that got too long was split, which can move the cursor to another piece
                    block = cursorBlock ?: return
                }
                continue
            }
            // at the start of the block: the text before the cursor is in the entry before it
            val previous = entries.getOrNull(entries.indexOf(block) - 1)
            if (previous is Entry.Block) {
                block = previous
                cursorBlock = previous
                cursorOffset = previous.text.length
                // nothing was deleted yet, so remaining stays
            } else {
                break // the start of the document, or a gap, is before the cursor
            }
        }
    }

    override fun textBeforeCursor(max: Int): CharSequence {
        val block = cursorBlock ?: return ""
        if (max <= 0) return ""
        val parts = mutableListOf<String>()
        var remaining = max
        // walk back from the cursor block through the blocks before it, stopping at a gap
        var at = entries.indexOf(block)
        while (at >= 0 && remaining > 0) {
            val entry = entries[at] as? Entry.Block ?: break
            val text = entry.text
            val end = if (entry === block) cursorOffset else text.length
            val endCodePoints = countCodePoints(text, 0, end)
            val take = minOf(remaining, endCodePoints)
            if (take > 0) {
                val start = charIndexOfCodePointColumn(text, endCodePoints - take)
                parts.add(text.substring(start, end))
                remaining -= take
            }
            at--
        }
        return parts.asReversed().joinToString("")
    }

    override fun setAll(text: CharSequence) {
        entries.clear()
        val block = Entry.Block(nextId++, text.toString(), null)
        entries.add(block)
        val pieces = splitBlock(block)
        // the cursor ends up at the very end of the text
        val last = pieces.last()
        cursorBlock = last
        cursorOffset = last.text.length
        version++
    }

    override fun writeAll(out: Writer) {
        // a gap makes writeTo throw, since there's no source to read it from
        snapshotForSave().writeTo(out, null, null)
    }

    override fun textIfShorterThan(limit: Int): CharSequence? {
        var total = 0
        for (entry in entries) {
            if (entry is Entry.Gap) return null // a document with any gap can't be copied yet
            total += (entry as Entry.Block).text.length
            if (total > limit) return null
        }
        return entries.joinToString("") { (it as Entry.Block).text.toString() }
    }

    internal val entryCount: Int get() = entries.size

    internal fun idAt(index: Int): Long = entries[index].id

    /** the key of a list item of entry [index]: its gap, or its block's first row */
    internal fun keyAt(index: Int): DocKey = when (val entry = entries[index]) {
        is Entry.Gap -> DocKey.Gap(entry.id)
        is Entry.Block -> DocKey.Row(entry.id, 0)
    }

    internal fun isGapAt(index: Int): Boolean = entries[index] is Entry.Gap

    internal fun textAt(index: Int): String = (entries[index] as Entry.Block).text.toString()

    /**
     * splits [block] if it's longer than 2 × [BLOCK_SIZE], keeping the cursor where it was if
     * it's in [block]: in the first piece whose end is at or after its old offset
     */
    private fun splitIfTooLong(block: Entry.Block) {
        if (block.text.length <= 2 * BLOCK_SIZE) return
        val hadCursor = cursorBlock === block
        val oldOffset = cursorOffset
        val pieces = splitBlock(block)
        if (!hadCursor) return
        var start = 0
        for (piece in pieces) {
            val end = start + piece.text.length
            if (end >= oldOffset) {
                cursorBlock = piece
                cursorOffset = oldOffset - start
                return
            }
            start = end
        }
    }

    /**
     * moves the next entry's text onto the end of [block] if the next entry is a block, so a
     * line whose "\n" was just deleted stays in one block. Splits the result if it's too long
     */
    private fun mergeNextInto(block: Entry.Block) {
        val at = entries.indexOf(block)
        val next = entries.getOrNull(at + 1) as? Entry.Block ?: return
        block.insert(block.text.length, next.text.toString())
        entries.removeAt(at + 1)
        splitIfTooLong(block)
    }

    /** the cursor block and the entry right before it, so backspace can always reach further back */
    private fun isProtected(at: Int): Boolean {
        val block = cursorBlock ?: return false
        val atCursor = entries.indexOf(block)
        return at == atCursor || at == atCursor - 1
    }

    /** neighboring source gaps whose ranges touch merge into one; scratch gaps never merge */
    private fun mergeSourceGaps() {
        var i = 0
        while (i + 1 < entries.size) {
            val a = entries[i]
            val b = entries[i + 1]
            if (a is Entry.Gap && b is Entry.Gap &&
                a.range.store == Store.Source && b.range.store == Store.Source &&
                a.range.end == b.range.start
            ) {
                entries[i] = Entry.Gap(a.id, ByteRange(Store.Source, a.range.start, b.range.end))
                entries.removeAt(i + 1)
                // don't advance: the merged gap may touch the next one too
            } else {
                i++
            }
        }
    }

    /**
     * cuts [block]'s text into pieces of about [BLOCK_SIZE] chars, in place, and returns
     * them in order (the first one is [block] itself, keeping its id). A cut goes just
     * after the last "\n" in the piece's first [BLOCK_SIZE] chars; with no "\n" there, it
     * goes at [BLOCK_SIZE], moved back one char if that's between a surrogate pair.
     */
    private fun splitBlock(block: Entry.Block): List<Entry.Block> {
        val text = block.text
        // find the cut positions first: each cut is just after the last "\n" in the piece's
        // first BLOCK_SIZE chars, or at a code point boundary when there's no "\n"
        val cuts = MutableIntList()
        var pieceStart = 0
        while (text.length - pieceStart > BLOCK_SIZE) {
            val windowEnd = pieceStart + BLOCK_SIZE
            var cut = text.lastIndexOf('\n', windowEnd - 1)
            if (cut < pieceStart) cut = -1 // no line break in this piece's window
            cuts.add(if (cut >= 0) cut + 1 else fallbackCut(text, windowEnd))
            pieceStart = cuts.last()
        }
        if (cuts.isEmpty()) return listOf(block)
        // the block keeps the first piece; the rest become new blocks, in order, right after it
        val newBlocks = ArrayList<Entry.Block>(cuts.size)
        var start = cuts[0]
        for (i in 1 until cuts.size) {
            newBlocks.add(Entry.Block(nextId++, text.substring(start, cuts[i]), null))
            start = cuts[i]
        }
        newBlocks.add(Entry.Block(nextId++, text.substring(start), null))
        block.truncate(cuts[0])
        var insertAt = entries.indexOf(block)
        for (newBlock in newBlocks) {
            entries.add(++insertAt, newBlock)
        }
        return listOf(block) + newBlocks
    }

    /** the char index to cut [text] at near [at], moved back if that would split a surrogate pair */
    private fun fallbackCut(text: CharSequence, at: Int): Int =
        if (text.isInsideSurrogatePair(at)) at - 1 else at

    /**
     * the file position just after the first "\n" byte in [read], or the first byte where
     * (b & 0xC0) != 0x80 if there's no "\n" — a cut never splits a character or a "\r\n"
     */
    private fun cutAfterFirstNewline(read: ByteArray, readStart: Long): Long {
        val newline = read.indexOfFirst { it == '\n'.code.toByte() }
        if (newline >= 0) return readStart + newline + 1
        val lead = read.indexOfFirst { (it.toInt() and 0xC0) != 0x80 }
        return readStart + if (lead >= 0) lead else read.size
    }

    /**
     * the file position just after the last "\n" byte in [read], or the position of the
     * last byte where (b & 0xC0) != 0x80 if there's no "\n" (the cut goes before it)
     */
    private fun cutAfterLastNewline(read: ByteArray, readStart: Long): Long {
        val newline = read.indexOfLast { it == '\n'.code.toByte() }
        if (newline >= 0) return readStart + newline + 1
        val lead = read.indexOfLast { (it.toInt() and 0xC0) != 0x80 }
        return readStart + if (lead >= 0) lead else read.size
    }

    /**
     * decodes [bytes] from [from] (inclusive) to [to] (exclusive) — file bytes starting at
     * [fileStart] — as UTF-8, skipping a leading BOM if the range starts at byte 0, then
     * turns "\r\n" into "\n". A cut never falls between "\r" and "\n": either it's right
     * after a "\n", or the read had no "\n" in it at all.
     */
    private fun decodeSource(bytes: ByteArray, from: Int, to: Int, fileStart: Long): String {
        var start = from
        if (fileStart == 0L && to >= 3 &&
            bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()
        ) start = from + 3
        return String(bytes, start, to - start, StandardCharsets.UTF_8).replace("\r\n", "\n")
    }

    /** the char index of the [column]-th code point of [text] */
    private fun charIndexOfCodePointColumn(text: CharSequence, column: Int): Int {
        var i = 0
        var seen = 0
        while (seen < column && i < text.length) {
            i += Character.charCount(Character.codePointAt(text, i))
            seen++
        }
        return i
    }
}