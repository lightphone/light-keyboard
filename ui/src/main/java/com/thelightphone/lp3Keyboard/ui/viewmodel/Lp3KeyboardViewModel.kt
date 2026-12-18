package com.thelightphone.lp3Keyboard.ui.viewmodel

import com.thelightphone.lp3Keyboard.ui.KeyboardOptions
import com.thelightphone.lp3Keyboard.ui.LayoutOptions
import com.thelightphone.lp3Keyboard.ui.Lp3KeyboardCallback
import com.thelightphone.lp3Keyboard.ui.Lp3KeyboardSwipeCallback
import com.thelightphone.lp3Keyboard.ui.SpecialKey
import com.thelightphone.lp3Keyboard.ui.layout.Layout
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale

interface Lp3KeyboardViewModel<SwipeResultType> : Lp3KeyboardCallback, Lp3KeyboardSwipeCallback<SwipeResultType> {
    val layoutFlow: StateFlow<Layout>
    val keyboardOptionsFlow: StateFlow<KeyboardOptions>
    val layoutOptionsFlow: StateFlow<LayoutOptions>
    fun cancelHeldKeys()

    /** Called by the IME after each character to handle system-requested caps. */
    fun setCapsMode(enabled: Boolean)

    /** the menu showing in place of the keys (edit actions, spelling suggestions), or null */
    val overlayMenu: StateFlow<OverlayMenu?>

    fun showEditMenu()

    /**
     * shows the suggestions for the misspelled [word] as an overlay, after querying via [fetch]
     * Picking one closes the menu and hands it to [onPick]
     */
    fun showSuggestions(word: String, fetch: suspend () -> List<String>, onPick: (String) -> Unit)

    /** a suggestion from the open suggestions menu was picked */
    fun onSuggestionPicked(suggestion: String)

    /** the keyboard's language, for UI around it like the edit menu's labels. A layout that isn't
     *  English overrides it with its [com.thelightphone.lp3Keyboard.ui.layout.LayoutRegistryItem]'s */
    val locale: Locale
        get() = Locale.ENGLISH

    /**
     * the back button, which closes whatever the close button would: the edit menu, or a
     * sub-layout like emoji or special characters
     */
    fun onBack()
}

val defaultEmojis = listOf(
    "😅",
    "☺️",
    "🙃",
    "😍",
    "😜",
    "😂",
    "😭",
    "😎",
    "🙌",
    "👍",
    "👎",
    "🤞",
    "✌️",
    "👌",
    "👋",
    "🙏",
    "✨",
    "🔥",
    "❤️",
    "💔",
    "🏆",
    "🎯",
    "👑",
    "👀"
).map { it.codePointAt(0) }

enum class CapsMode { Off, Single, Locked }

interface Lp3RepeatableKeyboardCallback : Lp3KeyboardCallback {
    fun onKeyRepeated(code: Int)
    fun onSpecialKeyRepeated(specialKey: SpecialKey)
}
