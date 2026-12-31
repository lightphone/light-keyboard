package com.thelightphone.lp3Keyboard.ui.document



import java.io.Writer
import java.nio.charset.StandardCharsets

/**
 * A read-only, ordered copy of a [com.thelightphone.lp3Keyboard.ui.document.BlockDocument]'s entries,
 * for saving on another thread.
 */
class SaveSnapshot(private val parts: List<Part>) {

    /** one piece of the document, in order: a loaded block's text, or a gap's byte range */
    sealed interface Part {
        /** a loaded block's text */
        data class Block(val text: String) : Part

        /** a gap: a byte range of the source or the scratch file */
        data class Gap(val range: ByteRange) : Part
    }

    /**
     * writes the whole document to [out]. [source] and [scratch] may be null only if the
     * snapshot has no ranges of the corresponding store; then writing that range throws.
     */
    fun writeTo(out: Writer, source: TextSource?, scratch: ScratchFile?) {
        for (part in parts) {
            when (part) {
                is Part.Block -> out.write(part.text)
                is Part.Gap -> when (part.range.store) {
                    Store.Source -> writeSourceRange(out, source, part.range)
                    Store.Scratch -> writeScratchRange(out, scratch, part.range)
                }
            }
        }
    }

    private fun writeSourceRange(out: Writer, source: TextSource?, range: ByteRange) {
        val source = source ?: throw IllegalStateException("saving a source range needs the source file")
        source.openRange(range.start, range.end).use { input ->
            // one normalizing writer per range: a "\r\n" pair never straddles two ranges,
            // so normalizing each range on its own is enough
            CrLfNormalizingWriter(out).use { normalizing ->
                val reader = input.bufferedReader(StandardCharsets.UTF_8)
                val chunk = CharArray(4096)
                var first = true
                while (true) {
                    val n = reader.read(chunk)
                    if (n <= 0) break
                    var from = 0
                    if (first && range.start == 0L && chunk[0] == '\uFEFF') from = 1 // skip the BOM
                    first = false
                    normalizing.write(chunk, from, n - from)
                }
                normalizing.close() // flushes a held-back lone "\r", but doesn't close `out`
            }
        }
    }

    private fun writeScratchRange(out: Writer, scratch: ScratchFile?, range: ByteRange) {
        val scratch = scratch ?: throw IllegalStateException("saving a scratch range needs the scratch file")
        // scratch content is final text: no BOM, no "\r\n" conversion
        out.write(String(scratch.read(range.start, range.end), StandardCharsets.UTF_8))
    }
}