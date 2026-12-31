package com.thelightphone.lp3Keyboard.ui

import com.thelightphone.lp3Keyboard.ui.document.ScratchFile
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class ScratchFileTest {

    private fun tempFile(): File = File.createTempFile("scratchfile", ".bin").apply { deleteOnExit() }

    @Test
    fun `append returns the offset the bytes start at and read gives them back`() {
        val file = tempFile()
        ScratchFile(file).use { scratch ->
            assertEquals(0, scratch.append("hello".toByteArray()))
            assertEquals(5, scratch.append(" world".toByteArray()))
            assertArrayEquals("hello world".toByteArray(), scratch.read(0, 11))
            assertArrayEquals("world".toByteArray(), scratch.read(6, 11))
            assertArrayEquals(ByteArray(0), scratch.read(3, 3))
            assertEquals(11L, file.length())
        }
    }

    @Test
    fun `close deletes the file`() {
        val file = tempFile()
        val scratch = ScratchFile(file)
        scratch.append("x".toByteArray())
        scratch.close()
        assertFalse(file.exists())
    }

    @Test
    fun `an existing file is truncated when the scratch file opens`() {
        // a session's scratch file always starts empty, even if one is left over
        val file = tempFile()
        file.writeBytes("old bytes".toByteArray())
        ScratchFile(file).use { scratch ->
            assertEquals(0, scratch.append("new".toByteArray()))
            assertArrayEquals("new".toByteArray(), scratch.read(0, 3))
        }
    }

    @Test
    fun `read rejects ranges outside the file`() {
        ScratchFile(tempFile()).use { scratch ->
            scratch.append("abc".toByteArray())
            for ((start, end) in listOf(-1L to 2L, 0L to 4L, 2L to 1L)) {
                try {
                    scratch.read(start, end)
                    throw AssertionError("read($start, $end) should have thrown")
                } catch (expected: IllegalArgumentException) {
                }
            }
        }
    }

    @Test
    fun `many appends stay in order`() {
        ScratchFile(tempFile()).use { scratch ->
            var offset = 0L
            val expected = StringBuilder()
            repeat(200) { i ->
                val bytes = "block$i ".toByteArray()
                assertEquals(offset, scratch.append(bytes))
                expected.append("block$i ")
                offset += bytes.size
            }
            assertArrayEquals(expected.toString().toByteArray(), scratch.read(0, offset))
        }
    }

    @Test
    fun `concurrent appends all land`() {
        val file = tempFile()
        val scratch = ScratchFile(file)
        try {
            val threads = 4
            val pool = Executors.newFixedThreadPool(threads)
            val done = IntArray(threads)
            val jobs = (0 until threads).map { t ->
                pool.submit {
                    repeat(50) { i ->
                        // the offset each append returns depends on when it lands; what
                        // matters is that every append lands exactly once, in one piece
                        scratch.append("t$t-$i ".toByteArray())
                    }
                    done[t] = 1
                }
            }
            jobs.forEach { it.get(30, TimeUnit.SECONDS) }
            pool.shutdown()
            assertTrue(done.all { it == 1 })
            // every append landed exactly once: positional writes don't interleave
            val text = String(scratch.read(0, file.length()), Charsets.UTF_8)
            for (t in 0 until threads) {
                assertEquals(50, Regex("t$t-\\d+ ").findAll(text).count())
            }
        } finally {
            scratch.close()
        }
    }
}