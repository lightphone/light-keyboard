package com.thelightphone.lp3Keyboard.spellcheck

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The controller is plain coroutines, so virtual time covers all of it: the debounce while
 * typing, cancellation when a row scrolls away or changes, the cache and the concurrency limit.
 */
class SpellCheckControllerTest {

    private class RecordingChecker(val checked: MutableList<String>) : SpellChecker {
        override val name: String get() = "recording"

        override suspend fun check(text: String): Result<List<Misspelling>> {
            checked += text
            return Result.success(listOf(Misspelling(0, text.length)))
        }
    }

    @Test
    fun `check waits before running so typing doesn't start one per key`() = runTest {
        val checked = mutableListOf<String>()
        val controller = SpellCheckController<String>(RecordingChecker(checked), backgroundScope)
        controller.setVisible(listOf(VisibleRow("r0", "one")))
        advanceTimeBy(199) // the debounce is 200 ms
        assertEquals(emptyList<String>(), checked)
        advanceTimeBy(100)
        assertEquals(listOf("one"), checked)
    }

    @Test
    fun `a row whose text keeps changing is checked once, after it settles`() = runTest {
        val checked = mutableListOf<String>()
        val controller = SpellCheckController<String>(RecordingChecker(checked), backgroundScope)
        controller.setVisible(listOf(VisibleRow("r0", "one")))
        advanceTimeBy(200)
        controller.setVisible(listOf(VisibleRow("r0", "two")))
        advanceTimeBy(200)
        controller.setVisible(listOf(VisibleRow("r0", "three")))
        advanceTimeBy(301) // past the debounce, which was scheduled 300 ms ago
        assertEquals(listOf("three"), checked)
    }

    @Test
    fun `a row that scrolls away is cancelled`() = runTest {
        val cancelled = mutableListOf<String>()
        val checker = object : SpellChecker {
            override val name: String get() = "hangs"

            override suspend fun check(text: String): Result<List<Misspelling>> {
                try {
                    awaitCancellation()
                } finally {
                    cancelled += text
                }
            }
        }
        val controller = SpellCheckController<String>(checker, backgroundScope)
        controller.setVisible(listOf(VisibleRow("r0", "one")))
        advanceTimeBy(400) // past the debounce: the check is running and hangs
        assertEquals(emptyList<String>(), cancelled)
        controller.setVisible(emptyList())
        advanceTimeBy(1)
        assertEquals(listOf("one"), cancelled)
    }

    @Test
    fun `a row whose text changes cancels the old check and the old result never lands`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val entered = mutableListOf<String>()
        val checker = object : SpellChecker {
            override val name: String get() = "gated"

            override suspend fun check(text: String): Result<List<Misspelling>> {
                entered += text
                if (text == "one") gate.await() // the first check hangs until cancelled
                return Result.success(listOf(Misspelling(0, 1)))
            }
        }
        val controller = SpellCheckController<String>(checker, backgroundScope)
        controller.setVisible(listOf(VisibleRow("r0", "one")))
        advanceTimeBy(400)
        assertEquals(listOf("one"), entered)
        controller.setVisible(listOf(VisibleRow("r0", "two")))
        advanceTimeBy(400)
        assertEquals(listOf("one", "two"), entered)
        // only the settled text's result is in the map
        assertEquals(Result.success(listOf(Misspelling(0, 1))), controller.misspellings.value["r0"])
    }

    @Test
    fun `a row text that was already checked isn't checked again`() = runTest {
        val checked = mutableListOf<String>()
        val controller = SpellCheckController<String>(RecordingChecker(checked), backgroundScope)
        controller.setVisible(listOf(VisibleRow("r0", "one"), VisibleRow("r1", "two")))
        advanceTimeBy(400)
        assertEquals(listOf("one", "two"), checked)
        controller.setVisible(emptyList())
        advanceTimeBy(400)
        controller.setVisible(listOf(VisibleRow("r0", "one")))
        advanceTimeBy(400)
        assertEquals(listOf("one", "two"), checked) // served from the cache
        assertEquals(Result.success(listOf(Misspelling(0, 3))), controller.misspellings.value["r0"])
    }

    @Test
    fun `switching back and forth between two cached texts keeps results in sync`() = runTest {
        val checked = mutableListOf<String>()
        val controller = SpellCheckController<String>(RecordingChecker(checked), backgroundScope)
        controller.setVisible(listOf(VisibleRow("r0", "foo")))
        advanceTimeBy(400)
        controller.setVisible(listOf(VisibleRow("r0", "barbar")))
        advanceTimeBy(400)
        controller.setVisible(listOf(VisibleRow("r0", "foo")))
        advanceTimeBy(400)
        assertEquals(Result.success(listOf(Misspelling(0, 3))), controller.misspellings.value["r0"])
        controller.setVisible(listOf(VisibleRow("r0", "barbar")))
        advanceTimeBy(400)
        assertEquals(Result.success(listOf(Misspelling(0, 6))), controller.misspellings.value["r0"])
        assertEquals(listOf("foo", "barbar"), checked) // both served from cache
    }

    @Test
    fun `only three checks run at once`() = runTest {
        var inFlight = 0
        var max = 0
        val checker = object : SpellChecker {
            override val name: String get() = "counting"

            override suspend fun check(text: String): Result<List<Misspelling>> {
                inFlight++
                max = maxOf(max, inFlight)
                try {
                    delay(1000)
                } finally {
                    inFlight--
                }
                return Result.success(emptyList())
            }
        }
        val controller = SpellCheckController<String>(checker, backgroundScope)
        controller.setVisible((0 until 6).map { VisibleRow("r$it", "w$it") })
        advanceTimeBy(5000)
        assertEquals(3, max)
        assertEquals(6, controller.misspellings.value.size)
    }

    /** flags every whitespace-separated word */
    private object EveryWordChecker : SpellChecker {
        override val name: String get() = "every-word"

        override suspend fun check(text: String): Result<List<Misspelling>> =
            Result.success(
                Regex("""\S+""").findAll(text).map { Misspelling(it.range.first, it.range.last + 1) }.toList()
            )
    }

    @Test
    fun `skip rules drop flagged words, and links are skipped by default`() = runTest {
        val controller = SpellCheckController<String>(EveryWordChecker, backgroundScope)
        controller.setVisible(listOf(VisibleRow("r0", "see example.com now")))
        advanceTimeBy(400)
        assertEquals(Result.success(listOf(Misspelling(0, 3), Misspelling(16, 19))), controller.misspellings.value["r0"])
    }

    @Test
    fun `the controller runs the skip rules it's given`() = runTest {
        val skipShort = SkipRule { it.word.length < 4 }
        val controller = SpellCheckController<String>(EveryWordChecker, backgroundScope, skipRules = listOf(skipShort))
        controller.setVisible(listOf(VisibleRow("r0", "see example.com now")))
        advanceTimeBy(400)
        // no link rule this time: only the short words go
        assertEquals(Result.success(listOf(Misspelling(4, 15))), controller.misspellings.value["r0"])
    }

    @Test
    fun `a failed check is published as a failure, not cached, and tried again`() = runTest {
        val checked = mutableListOf<String>()
        var fail = true
        val checker = object : SpellChecker {
            override val name: String get() = "flaky"

            override suspend fun check(text: String): Result<List<Misspelling>> {
                checked += text
                return if (fail) Result.failure(IllegalStateException("engine died"))
                else Result.success(listOf(Misspelling(0, text.length)))
            }
        }
        val controller = SpellCheckController<String>(checker, backgroundScope)
        controller.setVisible(listOf(VisibleRow("r0", "one")))
        advanceTimeBy(400)
        assertEquals(listOf("one"), checked)
        assertTrue(controller.misspellings.value["r0"]!!.exceptionOrNull() is IllegalStateException)
        // the failure isn't cached: showing the row again checks it again
        fail = false
        controller.setVisible(emptyList())
        advanceTimeBy(1)
        controller.setVisible(listOf(VisibleRow("r0", "one")))
        advanceTimeBy(400)
        assertEquals(listOf("one", "one"), checked)
        assertEquals(Result.success(listOf(Misspelling(0, 3))), controller.misspellings.value["r0"])
    }
}
