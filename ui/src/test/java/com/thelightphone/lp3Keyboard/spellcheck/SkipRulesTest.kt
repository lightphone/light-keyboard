package com.thelightphone.lp3Keyboard.spellcheck

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SkipRulesTest {

    /** whether [SkipRules.Links] drops [word], flagged where it first appears in [text] */
    private fun linkSkips(text: String, word: String): Boolean {
        val start = text.indexOf(word)
        require(start >= 0) { "$word isn't in $text" }
        return SkipRules.Links.skip(FlaggedWord(text, Misspelling(start, start + word.length)))
    }

    // what the platform checker flagged on the device, in English, for a bug report
    private val urls = "see https://www.example.com/blog/2026/some-longer-article-title?ref=newsletter and " +
        "www.lightphone.com/products/lightphone-iii or example.com or github.com/lightphone/light-keyboard/pull/123 ok"

    @Test
    fun `the pieces of URLs the device flagged are skipped`() {
        for (piece in listOf(
            "https", "www.example.com", "some-longer-article-title", "www.lightphone.com",
            "lightphone-iii", "example.com", "github.com", "light-keyboard",
        )) assertTrue(piece, linkSkips(urls, piece))
    }

    @Test
    fun `words around the URLs are still checked`() {
        assertFalse(linkSkips(urls, "see"))
        assertFalse(linkSkips(urls, "ok"))
        assertFalse(linkSkips("a mispeled word", "mispeled"))
    }

    @Test
    fun `punctuation around a link doesn't hide it`() {
        assertTrue(linkSkips("go to example.com.", "example"))
        assertTrue(linkSkips("(see www.lightphone.com)", "lightphone"))
        assertTrue(linkSkips("\"https://x.io/a?b=c\",", "https"))
    }

    @Test
    fun `email addresses are links`() {
        assertTrue(linkSkips("write to someone@lightphone.com today", "someone"))
    }

    @Test
    fun `abbreviations and plain sentences aren't links`() {
        assertFalse(linkSkips("fruit, e.g. apples", "e.g"))
        assertFalse(linkSkips("in the U.S. today", "U.S"))
        assertFalse(linkSkips("the end. Next", "end"))
        assertFalse(SkipRules.Links.isLink("..."))
    }

    @Test
    fun `the token is the whitespace-delimited run around the flagged range`() {
        val text = "see github.com/lightphone/light-keyboard ok"
        val start = text.indexOf("lightphone")
        assertEquals("github.com/lightphone/light-keyboard", FlaggedWord(text, Misspelling(start, start + 10)).token)
    }
}
