package com.thelightphone.lp3Keyboard.spellcheck

import android.view.textservice.SuggestionsInfo
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class SystemSpellCheckerTest {
    @Test
    fun `with no platform manager the check fails`() = runBlocking {
        val checker = SystemSpellChecker(Locale.ENGLISH) { null }
        assertEquals("system", checker.name)
        assertTrue(checker.check("hello wrold").isFailure)
        checker.close()
    }

    @Test
    fun `blank text is not checked`() = runBlocking {
        val checker = SystemSpellChecker(Locale.ENGLISH) { null }
        assertEquals(Result.success(emptyList<Misspelling>()), checker.check("   "))
    }

    @Test
    fun `a word is misspelled when the engine flags it or offers corrections that aren't it`() {
        // the documented flag decides when the engine sets it
        assertTrue(wordIsMisspelled(SuggestionsInfo.RESULT_ATTR_LOOKS_LIKE_TYPO, emptyList(), "corect"))
        // without flags, the suggestion list decides: corrections that aren't the word
        assertTrue(wordIsMisspelled(0, listOf("correct"), "corect"))
        assertFalse(wordIsMisspelled(0, listOf("correct"), "correct"))
        assertFalse(wordIsMisspelled(0, listOf("CORRECT"), "correct"))
        // no suggestions at all: the engine accepted the word, so nothing to flag
        assertFalse(wordIsMisspelled(0, emptyList(), "anything"))
        // a word the engine says is in the dictionary is never misspelled, even if it also
        // returns suggestions (some engines offer completions for valid words)
        assertFalse(wordIsMisspelled(SuggestionsInfo.RESULT_ATTR_IN_THE_DICTIONARY, listOf("other"), "anything"))
        assertFalse(wordIsMisspelled(SuggestionsInfo.RESULT_ATTR_IN_THE_DICTIONARY, emptyList(), "anything"))
    }
}