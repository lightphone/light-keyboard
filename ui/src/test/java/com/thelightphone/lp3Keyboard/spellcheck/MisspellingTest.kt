package com.thelightphone.lp3Keyboard.spellcheck

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MisspellingTest {
    // "teh qiuck fox": "teh" is 0..3, "qiuck" is 4..9
    private val teh = Misspelling(0, 3, listOf("the"))
    private val qiuck = Misspelling(4, 9, listOf("quick"))
    private val misses = listOf(teh, qiuck)

    @Test
    fun `at finds the word under a caret offset, both ends included`() {
        assertEquals(teh, misses.at(0))
        assertEquals(teh, misses.at(3))
        assertEquals(qiuck, misses.at(4))
        assertEquals(qiuck, misses.at(9))
        assertNull(misses.at(10))
    }

    @Test
    fun `the word the cursor is in or next to isn't shown`() {
        assertEquals(misses, misses.shownWithCursorAt(-1))
        assertEquals(listOf(qiuck), misses.shownWithCursorAt(3))
        assertEquals(listOf(teh), misses.shownWithCursorAt(4))
        assertEquals(listOf(teh), misses.shownWithCursorAt(9))
        assertEquals(misses, misses.shownWithCursorAt(12))
    }

    @Test
    fun `a misspelling made with its suggestions hands them back, and compares by value`() = runTest {
        assertEquals(listOf("quick"), qiuck.suggestions())
        assertEquals(emptyList<String>(), Misspelling(0, 3).suggestions())
        assertEquals(Misspelling(4, 9, listOf("quick")), qiuck)
    }
}
