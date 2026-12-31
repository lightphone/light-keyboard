package com.thelightphone.lp3Keyboard.spellcheck

object NoSpellChecker : SpellChecker {
    override val name: String get() = "none"

    override suspend fun check(text: String): Result<List<Misspelling>> = Result.success(emptyList())
}
