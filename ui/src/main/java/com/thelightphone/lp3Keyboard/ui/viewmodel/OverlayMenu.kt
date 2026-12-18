package com.thelightphone.lp3Keyboard.ui.viewmodel

/** a menu the keyboard shows in place of its keys */
sealed interface OverlayMenu {
    /** copy, paste, clear */
    data object Edit : OverlayMenu

    /** suggestions for the misspelled [word] were asked for and haven't come back yet */
    data class PendingSuggestions(val word: String) : OverlayMenu

    /** the spellchecker's [suggestions] for the misspelled [word], best first */
    data class Suggestions(val word: String, val suggestions: List<String>) : OverlayMenu
}
