package com.thelightphone.lp3Keyboard.ui

import com.thelightphone.lp3Keyboard.ui.document.CrLfNormalizingWriter
import com.thelightphone.lp3Keyboard.ui.document.TextSource
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.io.FileInputStream
import java.io.StringWriter

class TextSourceTest {

    private fun sourceOf(bytes: ByteArray): TextSource {
        val file = File.createTempFile("textsource", ".txt")
        file.deleteOnExit()
        file.writeBytes(bytes)
        return TextSource(FileInputStream(file).channel)
    }

    @Test
    fun `size is the file length`() {
        sourceOf("hello".toByteArray()).use { assertEquals(5, it.size) }
        sourceOf(ByteArray(0)).use { assertEquals(0, it.size) }
    }

    @Test
    fun `read returns exactly the requested range`() {
        val bytes = "hello world".toByteArray()
        sourceOf(bytes).use { source ->
            assertArrayEquals(bytes, source.read(0, 11))
            assertArrayEquals("ello".toByteArray(), source.read(1, 5))
            assertArrayEquals("world".toByteArray(), source.read(6, 11))
            assertArrayEquals(ByteArray(0), source.read(3, 3))
        }
    }

    @Test
    fun `read rejects ranges outside the file`() {
        sourceOf("abc".toByteArray()).use { source ->
            for ((start, end) in listOf(-1L to 2L, 0L to 4L, 2L to 1L)) {
                try {
                    source.read(start, end)
                    throw AssertionError("read($start, $end) should have thrown")
                } catch (expected: IllegalArgumentException) {
                }
            }
        }
    }

    @Test
    fun `openRange streams the range and streams are independent`() {
        val bytes = "abcdefghij".toByteArray()
        sourceOf(bytes).use { source ->
            val stream = source.openRange(2, 7)
            val all = stream.readBytes()
            assertArrayEquals("cdefg".toByteArray(), all)
            // a second stream over an overlapping range starts at its own position
            assertArrayEquals("defg".toByteArray(), source.openRange(3, 7).readBytes())
            assertArrayEquals("abc".toByteArray(), source.openRange(0, 3).readBytes())
            // reading in small chunks gives the same bytes
            val small = source.openRange(0, 10)
            val collected = StringBuilder()
            val one = ByteArray(1)
            while (small.read(one) != -1) collected.append(one[0].toInt().toChar())
            assertEquals("abcdefghij", collected.toString())
        }
    }

    @Test
    fun `the CrLf writer turns pairs into one line feed and keeps a lone CR`() {
        fun normalized(vararg writes: String): String {
            val out = StringWriter()
            val writer = CrLfNormalizingWriter(out)
            writes.forEach { writer.write(it) }
            writer.close()
            return out.toString()
        }
        assertEquals("a\nb\n", normalized("a\r\nb\r\n"))
        // a pair split across two writes still normalizes
        assertEquals("a\nb", normalized("a\r", "\nb"))
        // a lone CR is content and stays
        assertEquals("a\rb", normalized("a\rb"))
        // a lone CR is content and stays; in "\r\r\n" the first is lone, the second pairs
        assertEquals("a\r\nb", normalized("a\r\r\nb"))
        // a trailing lone CR is emitted on close
        assertEquals("ab\r", normalized("ab\r"))
        // writes in many small pieces behave the same
        assertEquals("a\nb", normalized(*"a\r\nb".toCharArray().map { it.toString() }.toTypedArray()))
    }
}