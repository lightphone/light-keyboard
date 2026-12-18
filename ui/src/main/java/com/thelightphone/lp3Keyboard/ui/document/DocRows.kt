package com.thelightphone.lp3Keyboard.ui.document

import androidx.collection.IntList
import androidx.collection.MutableIntList
import com.thelightphone.lp3Keyboard.ui.document.DocKey
import com.thelightphone.lp3Keyboard.ui.isInsideSurrogatePair

/** one item of a [BlockDocument]'s list: a row of text, or a placeholder for a gap */
sealed interface DocItem {
    val key: DocKey

    /** one row of text: [text] starts at char [start] of block `key.blockId`. A row never crosses blocks */
    data class Row(override val key: DocKey.Row, val start: Int, val text: String) : DocItem

    /** one line tall, standing in for a gap's text that isn't in memory */
    data class Gap(val gapId: Long) : DocItem {
        override val key: DocKey.Gap get() = DocKey.Gap(gapId)
    }
}

/**
 * a place in a [DocRows] list
 * [charIndex] chars into the text of the row at [listIndex].
 *
 * [listIndex] is the row's index in the whole list (the same index the LazyColumn uses) so it
 * counts the gap placeholders before it too.
 */
data class RowPosition(val listIndex: Int, val charIndex: Int)

/** a line longer than this is cut into several rows, so the layout cost per row is bounded */
internal const val MAX_ROW_CHARS = 2000

/**
 * Essentially an optimized List wrapper for [DocItem] objects.
 * The rows and gap placeholders a [BlockDocument]'s list shows,
 * for one [BlockDocument.version].
 * Immutable, so the list can read it whenever it composes or prefetches an item.
 *
 * Note: the empty row after a block's last "\n" is the start of whatever comes next,
 * so only the document's last block shows it.
 *
 * **Keys** are [DocKey]s, so [indexOf] finds an item's index in constant time.
 * The list uses that to keep its place when rows are added or removed above the screen,
 * which its own key tracking can't do for jumps of more than ~100 items.
 *
 * [DefaultDocRows] is the implementation.
 */
interface DocRows {

    /** how many items the list has */
    val size: Int

    /** the list item at [index], with the row's text made now */
    operator fun get(index: Int): DocItem

    /** the [DocKey] of the list item at [index]: a row's key, or its gap's */
    fun key(index: Int): DocKey

    /** the index of the item with [key], or -1 if there's none. A row past a block's end gives its last row */
    fun indexOf(key: DocKey): Int

    /**
     * where the position [offset] of block [blockId] is in the list.
     * null if no row holds it (the block isn't in these rows,
     * or the position is just after a "\n" that ends a block before a gap)
     */
    fun locate(blockId: Long, offset: Int): RowPosition?

    /** every item, for tests */
    fun toList(): List<DocItem>
}

/**
 * where the rows of [text] start, as char offsets: 0, just after every "\n" (so text ending
 * with "\n" has an empty last row at its length), and the cuts in lines longer than
 * [MAX_ROW_CHARS]. A cut goes after the last whitespace before each [MAX_ROW_CHARS] mark, or
 * at exactly the mark if there's none, and never between the halves of a surrogate pair.
 */
internal fun rowStartsOf(text: String): IntList {
    // an IntList, not a List<Int>: no boxed Integer per row (a block can have thousands of rows,
    // and the edited block is rescanned on every keystroke)
    val out = MutableIntList()
    var lineStart = 0
    while (true) {
        val newline = text.indexOf('\n', lineStart)
        val lineEnd = if (newline < 0) text.length else newline
        out.add(lineStart)
        var pos = lineStart
        while (lineEnd - pos > MAX_ROW_CHARS) {
            val mark = pos + MAX_ROW_CHARS
            var i = mark - 1
            while (i >= pos && !text[i].isWhitespace()) i--
            var cut = if (i >= pos) i + 1 else mark
            if (cut > pos + 1 && text.isInsideSurrogatePair(cut)) cut--
            out.add(cut)
            pos = cut
        }
        if (newline < 0) break
        lineStart = newline + 1
    }
    return out
}

/** the last list index, or -1 when the list is empty */
val DocRows.lastIndex get() = size - 1
