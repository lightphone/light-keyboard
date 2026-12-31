package com.thelightphone.lp3Keyboard.ui.document

import java.io.Closeable
import java.io.EOFException
import java.io.InputStream
import java.io.Writer
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * Reads byte ranges of a UTF-8 text file.
 * Thread-safe: reads use positional [FileChannel.read], so any number of threads can read any range at once,
 * and no shared channel position is ever used.
 */
class TextSource(private val channel: FileChannel) : Closeable {

    /** the file's size in bytes, read once */
    val size: Long = channel.size()

    /** exactly the bytes in [start, end), in file order */
    fun read(start: Long, end: Long): ByteArray {
        require(start in 0..end && end <= size) {
            "range [$start, $end) is outside the $size-byte source"
        }
        return channel.readFully(start, end)
    }

    /**
     * a stream over the bytes in [start, end), for saving a gap without reading
     * it into memory first. Each stream has its own position; the channel is
     * never moved.
     */
    fun openRange(start: Long, end: Long): InputStream {
        require(start in 0..end && end <= size) {
            "range [$start, $end) is outside the $size-byte source"
        }
        return object : InputStream() {
            private var position = start

            override fun read(): Int {
                if (position >= end) return -1
                val one = ByteBuffer.allocate(1)
                val n = channel.read(one, position)
                if (n <= 0) return -1
                position++
                return one.get().toInt() and 0xFF
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (position >= end) return -1
                val n = channel.read(ByteBuffer.wrap(b, off, minOf(len, (end - position).toInt())), position)
                if (n <= 0) return -1
                position += n
                return n
            }

            override fun available(): Int = (end - position).toInt()

            override fun close() {
                // the stream doesn't own the channel; TextSource.close closes it
            }
        }
    }

    override fun close() {
        channel.close()
    }
}

/**
 * Reads exactly the bytes in [start, end) of this channel, in file order.
 * Positional: the position is passed to each [FileChannel.read], never stored on the channel, so any
 * number of threads can read any range at once. Shared by [TextSource] and [ScratchFile].
 */
internal fun FileChannel.readFully(start: Long, end: Long): ByteArray {
    val buffer = ByteBuffer.allocate((end - start).toInt())
    while (buffer.hasRemaining()) {
        val n = read(buffer, start + buffer.position())
        if (n <= 0) throw EOFException("channel ended at ${start + buffer.position()} before $end bytes were read")
    }
    return buffer.array()
}

/**
 * A [Writer] that turns "\r\n" into "\n" as it goes, holding back a trailing
 * "\r" until the next character is known, so a pair split across two writes
 * still normalizes. A lone "\r" is content and stays. Used to stream a gap's
 * raw bytes while saving.
 */
class CrLfNormalizingWriter(private val out: Writer) : Writer() {

    private companion object {
        /** flush the buffer to the underlying writer once it grows this much */
        const val FLUSH_AT = 8192
    }

    private val buffer = StringBuilder()
    private var pendingCR = false

    override fun write(cbuf: CharArray, off: Int, len: Int) {
        for (i in off until off + len) {
            val c = cbuf[i]
            if (c == '\r') {
                // a second "\r" means the first one was lone: it's content and stays
                if (pendingCR) buffer.append('\r')
                pendingCR = true
                continue
            }
            if (pendingCR) {
                pendingCR = false
                if (c == '\n') {
                    buffer.append('\n') // the \r\n pair became one \n
                } else {
                    buffer.append('\r') // a lone \r is content
                    buffer.append(c)
                }
            } else {
                buffer.append(c)
            }
        }
        if (buffer.length >= FLUSH_AT) flushBuffer()
    }

    override fun flush() {
        flushBuffer()
        out.flush()
    }

    /**
     * Emits anything held back (a trailing lone "\r") and flushes, but does
     * not close the underlying writer. Gaps are written one after another
     * through this writer into the same output.
     */
    override fun close() {
        if (pendingCR) {
            buffer.append('\r')
            pendingCR = false
        }
        flushBuffer()
    }

    private fun flushBuffer() {
        if (buffer.isNotEmpty()) {
            out.write(buffer.toString())
            buffer.setLength(0)
        }
    }
}