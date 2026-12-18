package com.thelightphone.lp3Keyboard.ui.document

import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * An append-only file for edited blocks dropped from memory, one per Multi session in the
 * keyboard app's cacheDir. Thread-safe: appends and reads use positional channel operations,
 * so no shared channel position is ever used. It's only appended to, never rewritten: a
 * block that's dropped, reloaded, edited and dropped again is appended again, and the old
 * bytes are just never read.
 */
class ScratchFile(private val file: File) : Closeable {

    private val channel: FileChannel = RandomAccessFile(file, "rw").channel

    init {
        // a session's scratch file always starts empty, even if one is left over
        channel.truncate(0)
    }

    /** writes [bytes] at the end of the file and returns the offset they start at */
    @Synchronized
    fun append(bytes: ByteArray): Long {
        val position = channel.size()
        val buffer = ByteBuffer.wrap(bytes)
        while (buffer.hasRemaining()) {
            // positional write: the position is passed in, never stored on the channel
            val n = channel.write(buffer, position + buffer.position())
            if (n <= 0) throw java.io.IOException("scratch file ended at ${position + buffer.position()} before ${position + bytes.size} bytes were written")
        }
        return position
    }

    /** exactly the bytes in [start, end), in file order */
    fun read(start: Long, end: Long): ByteArray {
        val size = channel.size()
        require(start >= 0 && end >= start && end <= size) {
            "range [$start, $end) is outside the $size-byte scratch file"
        }
        return channel.readFully(start, end)
    }

    /** closes the channel and deletes the file */
    override fun close() {
        channel.close()
        file.delete()
    }
}