package com.thelightphone.lp3Keyboard.ui.document

import androidx.collection.IntList
import androidx.collection.MutableIntList
import androidx.collection.MutableLongIntMap
import com.thelightphone.lp3Keyboard.ui.document.DocKey

/**
 * The [DocRows] implementation. See [DocRows] for what the list is and what each
 * operation does.
 */
class DefaultDocRows internal constructor(private val entries: List<Entry>) : DocRows {

    /** one block or gap as of this version, and how many list items it shows */
    internal sealed interface Entry {
        val id: Long
        val count: Int

        /** a loaded block: its [text], where its rows start, and how many of them show */
        class Block(
            override val id: Long,
            val text: String,
            val rowStarts: IntList,
            override val count: Int
        ) : Entry

        class Gap(override val id: Long) : Entry {
            override val count get() = 1
        }
    }

    /** the list index of each entry's first item */
    private val starts = MutableIntList(entries.size)

    /** each entry's index in [entries], by id */
    private val entryById = MutableLongIntMap(entries.size)

    override val size: Int

    init {
        var index = 0
        entries.forEachIndexed { k, entry ->
            starts.add(index)
            index += entry.count
            entryById[entry.id] = k
        }
        size = index
    }

    override fun get(index: Int): DocItem {
        val k = entryOf(index)
        val block = entries[k] as? Entry.Block ?: return DocItem.Gap(entries[k].id)
        val rs = block.rowStarts
        val row = index - starts[k]
        // up to the next row's start, minus the "\n" that ends the line, or to the block's end
        var end = if (row + 1 < rs.size) rs[row + 1] else block.text.length
        if (end > rs[row] && block.text[end - 1] == '\n') end--
        val key = DocKey.Row(block.id, row)
        return DocItem.Row(key, rs[row], block.text.substring(rs[row], end))
    }

    override fun key(index: Int): DocKey {
        val k = entryOf(index)
        return when (val entry = entries[k]) {
            is Entry.Gap -> DocKey.Gap(entry.id)
            is Entry.Block -> DocKey.Row(entry.id, index - starts[k])
        }
    }

    override fun indexOf(key: DocKey): Int = when (key) {
        is DocKey.Gap -> entryAt(key.gapId)
            ?.takeIf { entries[it] is Entry.Gap }
            ?.let { starts[it] }
            ?: -1

        is DocKey.Row -> entryAt(key.blockId)
            ?.takeIf { entries[it] is Entry.Block && entries[it].count > 0 }
            ?.let { starts[it] + key.indexInBlock.coerceIn(0, entries[it].count - 1) }
            ?: -1
    }

    override fun locate(blockId: Long, offset: Int): RowPosition? {
        val k = entryAt(blockId) ?: return null
        val block = entries[k] as? Entry.Block ?: return null
        if (offset < 0 || offset > block.text.length) return null
        // the last row starting at or before the offset, at a cut inside a line that's the
        // later row, at its start
        val row = lastAtOrBefore(block.rowStarts, offset)
        if (row >= block.count) {
            // the hidden empty row after the block's last "\n": the start of the next block
            val next = entries.getOrNull(k + 1) as? Entry.Block ?: return null
            return locate(next.id, 0)
        }
        return RowPosition(listIndex = starts[k] + row, charIndex = offset - block.rowStarts[row])
    }

    private fun entryAt(id: Long): Int? = entryById.getOrDefault(id, -1).takeIf { it >= 0 }

    override fun toList(): List<DocItem> = List(size) { get(it) }

    /**
     * the entry holding list index [index]: the last one whose first item is at or before it.
     * an entry with no items has the same start as the next one, so it's never picked
     */
    private fun entryOf(index: Int): Int {
        require(index in 0 until size) { "index $index out of 0 until $size" }
        return lastAtOrBefore(starts, index)
    }

    /** the largest i with values[i] <= target; values is sorted and values[0] <= target */
    private fun lastAtOrBefore(values: IntList, target: Int): Int {
        var lo = 0
        var hi = values.lastIndex
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (values[mid] <= target) lo = mid else hi = mid - 1
        }
        return lo
    }
}
