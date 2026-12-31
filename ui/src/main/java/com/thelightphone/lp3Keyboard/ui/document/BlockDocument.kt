package com.thelightphone.lp3Keyboard.ui.document

import com.thelightphone.lp3Keyboard.ui.EditableText

/**
 * Where the cursor sits in a [BlockDocument]: a char index into one block's text, never
 * inside a surrogate pair.
 */
data class TextPosition(val blockId: Long, val offset: Int)

/** which file a gap's bytes live in: the caller's read-only source, or the session's scratch file */
enum class Store { Source, Scratch }

/** bytes [start] (inclusive) to [end] (exclusive) of [store]: where a gap's text lives on disk */
data class ByteRange(val store: Store, val start: Long, val end: Long)

/**
 * An [EditableText] that keeps the text in pieces instead of one whole string, so neither
 * editing nor saving has to hold the whole document in memory.
 *
 * The document is an ordered list of entries: loaded blocks of text (about 64 KiB characters
 * each), and gaps — byte ranges of the source or scratch file that aren't in memory.
 * Blocks far from the screen are dropped ([dropFarBlocks]). Unedited ones become source gaps
 * again; edited ones are appended to the scratch file and then become scratch gaps.
 *
 * **Lines stay in one block.** Every block that another block follows ends with "\n", so a
 * line never crosses from one block into the next. Loads cut blocks just after a "\n" (splits
 * do too) and two editing rules keep it that way:
 * - inserting just after a block's last "\n" inserts at the start of the next block instead
 *   (the same place in the text)
 * - a backspace that deletes a block's last "\n" merges the next block into it
 *
 * The exception is a single line longer than a block, which has to be cut mid-line: its rows
 * break at the block edge.
 *
 * A [BlockDocument] is main-thread only and never does I/O itself: file reads and scratch
 * appends happen in [TextSource] and [ScratchFile] on a background dispatcher, and the results
 * come back through [applyLoad] and [applyScratchWrite]. Changes are reported through [version].
 * [DefaultBlockDocument] is the implementation.
 */
interface BlockDocument : EditableText {

    /** what to read, and whether to load the end ([fromEnd]) or the start of [gap] */
    data class LoadRequest(
        val gap: DocKey.Gap,
        val store: Store,
        /** the gap as it was when asked, for the stale check */
        val gapStart: Long,
        val gapEnd: Long,
        /** the bytes to read from [store] */
        val readStart: Long,
        val readEnd: Long,
        val fromEnd: Boolean,
    )

    /** a block's text, handed out by [dropFarBlocks] to be appended to the scratch file */
    class ScratchWrite(val blockId: Long, val editCount: Long, val bytes: ByteArray)

    /** changes whenever the entries or any text change; not on cursor moves */
    val version: Long

    /** the cursor - null while no block is loaded (keys do nothing then) */
    val cursor: TextPosition?

    /** clamps [position]'s offset into the block and moves it off a surrogate pair's middle; ignored if the block isn't loaded */
    fun moveCursor(position: TextPosition)

    /**
     * replaces [expected] at [at] with [replacement] and puts the cursor after it: a spelling
     * suggestion picked for a word. Does nothing and returns false when the text there isn't
     * [expected] any more (edited since, or the block was dropped to a gap), so a stale pick
     * can't overwrite the wrong text. Neither string may contain a newline: a word never does,
     * and a block's lines stay whole only if a replacement can't add or remove one.
     */
    fun replace(at: TextPosition, expected: String, replacement: String): Boolean

    /**
     * forgets everything and becomes one source gap over [0, sourceSize), or one empty
     * block if sourceSize == 0. The cursor is null afterwards.
     */
    fun startLoading(sourceSize: Long)

    /**
     * what to read to load the end (fromEnd) or the start of gap [key];
     * null if there's no such gap (loaded or merged since)
     */
    fun loadRequest(key: DocKey.Gap, fromEnd: Boolean): LoadRequest?

    /**
     * applies [bytes] read for [request];
     * false if the gap is gone or has changed since the request was made.
     */
    fun applyLoad(request: LoadRequest, bytes: ByteArray): Boolean

    /** the last gap, or null if there are none (for the first load of a session) */
    fun lastGap(): DocKey.Gap?

    /** the entry right before the cursor block if it's a gap, otherwise null */
    fun gapBeforeCursor(): DocKey.Gap?

    /**
     * drops blocks more than [distance] entries from all of [keep] (the list items on
     * screen: a row keeps its block, a gap placeholder its gap). Empty blocks are removed, unedited ones become source gaps again, and
     * edited ones are returned as [ScratchWrite]s to append to the scratch file; they
     * stay loaded until [applyScratchWrite] says their bytes are on disk. The block
     * holding the cursor and the entry right before it are never dropped.
     */
    fun dropFarBlocks(keep: Set<DocKey>, distance: Int = 3): List<ScratchWrite>

    /**
     * [write]'s bytes were appended to the scratch file at [start]: turns its block into
     * a scratch gap over those bytes, unless the block is gone, was edited again since,
     * or is now protected. Returns whether the block was replaced.
     */
    fun applyScratchWrite(write: ScratchWrite, start: Long): Boolean

    /** a read-only copy of the entries, for saving on another thread */
    fun snapshotForSave(): SaveSnapshot

    /**
     * the rows and gap placeholders to render, for this [version]. Built from each block's
     * cached row starts, in time proportional to the number of entries; a row's text is only
     * made when the list asks for that row. See [DocRows] for how blocks become rows.
     */
    fun rows(): DocRows

    /** the position [index] chars into [row]. A row never crosses blocks, so it's in the row's own block */
    fun positionInRow(row: DocItem.Row, index: Int): TextPosition

    /** where the cursor is in [rows]: the row that holds it and how far into its text; null if no row does */
    fun cursorLocation(rows: DocRows): RowPosition?
}