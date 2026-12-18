package com.thelightphone.lp3Keyboard.ui.document

import androidx.collection.IntList
import java.nio.charset.StandardCharsets

internal sealed interface Entry {
    val id: Long

    /**
     * loaded text. [origin] is the byte range it was read from, null once it's been edited.
     * The text only changes through [insert], [delete] and [truncate], which all record the
     * edit.
     */
    class Block(override val id: Long, text: String, origin: ByteRange?) : Entry {
        private val content = StringBuilder(text)

        val text: CharSequence get() = content

        /** the text and its row starts as of [editCount], for [rows]. rebuilt after an edit */
        private var rowCache: RowCache? = null

        fun rowCache(): RowCache {
            rowCache?.let { if (it.editCount == editCount) return it }
            val text = content.toString()
            return RowCache(editCount, text, rowStartsOf(text)).also { rowCache = it }
        }

        fun endsWithNewline(): Boolean = content.isNotEmpty() && content[content.length - 1] == '\n'

        var origin: ByteRange? = origin
            private set

        /** +1 on every change to [text] */
        var editCount = 0L
            private set

        /** the [editCount] a [BlockDocument.ScratchWrite] was last handed out for; guards against appending twice */
        private var writeRequestedAt = -1L

        fun insert(at: Int, text: String) {
            content.insert(at, text)
            recordEdit()
        }

        fun delete(from: Int, to: Int) {
            content.delete(from, to)
            recordEdit()
        }

        fun truncate(at: Int) = delete(at, content.length)

        /**
         * the write that saves this block's edited text to the scratch file, once per edit:
         * null if it's unedited (it can go back to its [origin]) or a write for this edit was
         * already handed out
         */
        fun takeScratchWrite(): BlockDocument.ScratchWrite? {
            if (origin != null || writeRequestedAt == editCount) return null
            writeRequestedAt = editCount
            return BlockDocument.ScratchWrite(id, editCount, content.toString().toByteArray(StandardCharsets.UTF_8))
        }

        private fun recordEdit() {
            origin = null
            editCount++
        }
    }

    /** text that isn't in memory, given as a byte range of the source or scratch file */
    class Gap(override val id: Long, var range: ByteRange) : Entry
}

internal class RowCache(val editCount: Long, val text: String, val rowStarts: IntList)
