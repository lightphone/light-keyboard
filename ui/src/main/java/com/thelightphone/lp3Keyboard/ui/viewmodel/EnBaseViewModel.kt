package com.thelightphone.lp3Keyboard.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.thelightphone.lp3Keyboard.ui.EditAction
import com.thelightphone.lp3Keyboard.ui.KeyboardOptions
import com.thelightphone.lp3Keyboard.ui.LayoutOptions
import com.thelightphone.lp3Keyboard.ui.Lp3KeyboardSwipeCallback
import com.thelightphone.lp3Keyboard.ui.SpecialKey
import com.thelightphone.lp3Keyboard.ui.SpecialKey.Close
import com.thelightphone.lp3Keyboard.ui.layout.EnShared
import com.thelightphone.lp3Keyboard.ui.layout.Layout
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * An abstract view model for the base, shared logic for English keyboards.
 *
 * Typically, setting initial, lower, upper, and capslock layouts is enough to define a standard
 * English keyboard.
 */
abstract class EnBaseViewModel<SwipeResult>(
    private val passedCallback: Lp3RepeatableKeyboardCallback,
    private val swipeCallback: Lp3KeyboardSwipeCallback<SwipeResult>?,
    private val haptic: () -> Unit = {},
    private val optionsForLayout: (Layout) -> LayoutOptions = {
        LayoutOptions(
            displayCloseButton = true
        )
    },
    override val keyboardOptionsFlow: StateFlow<KeyboardOptions> = MutableStateFlow(
        KeyboardOptions(
            defaultEmojis,
            displayReturn = true,
            displayVoice = true,
            enableKeyAnimation = true,
            swipeEnabled = false
        )
    ),
    val initialLayout: Layout,
    val lowerCaseLayout: Layout,
    val upperCaseLayout: Layout,
    val capsLockedLayout: Layout,
    override val locale: Locale = Locale.ENGLISH
) : ViewModel(), Lp3KeyboardViewModel<SwipeResult> {

    var previousLayout: Layout? = null
        private set

    private var swipeActive = false

    private val delegateCallback: Lp3RepeatableKeyboardCallback?
        get() = passedCallback.takeUnless { swipeActive }

    override val layoutFlow: MutableStateFlow<Layout> = MutableStateFlow(initialLayout)

    private fun setLayout(layout: Layout) {
        previousLayout = layoutFlow.value
        layoutOptionsFlow.value = optionsForLayout(layout)
        layoutFlow.value = layout
    }

    override val layoutOptionsFlow = MutableStateFlow(optionsForLayout(initialLayout))

    companion object {
        private const val REPEAT_INTERVAL_MS = 350L
    }

    private val heldSpecialKeys = mutableMapOf<SpecialKey, Job>()
    private val heldKeys = mutableMapOf<Int, Job>()

    /** what picking a suggestion does, while the suggestions menu is open: set by [showSuggestions] */
    private var pickAction: ((String) -> Unit)? = null

    /** the suggestions being fetched for the pending menu; cancelled when the menu closes */
    private var suggestionsJob: Job? = null

    override fun cancelHeldKeys() {
        heldSpecialKeys.values.forEach { it.cancel() }
        heldSpecialKeys.clear()
        heldKeys.values.forEach { it.cancel() }
        heldKeys.clear()
    }

    var capsMode: CapsMode = CapsMode.Off
        private set

    private fun showAlphabetLayout() {
        setLayout(
            when (capsMode) {
                CapsMode.Off -> lowerCaseLayout
                CapsMode.Single -> upperCaseLayout
                CapsMode.Locked -> capsLockedLayout
            }
        )
    }

    protected open fun isOnSymbolsOrNumbers() =
        layoutFlow.value is EnShared.SymbolsLayout || layoutFlow.value is EnShared.NumberLayout

    override fun onKeyPressed(code: Int) {
        haptic()
        delegateCallback?.onKeyPressed(code)
    }

    override fun onSpecialKeyPressed(key: SpecialKey) {
        haptic()
        delegateCallback?.onSpecialKeyPressed(key)
    }

    override fun onKeyReleased(code: Int) {
        heldKeys.remove(code)?.apply {
            cancel()
            return // swallow on key released if held
        }
        // eagerly drop single-caps so fast typists see lowercase before the IME round-trip
        if (capsMode == CapsMode.Single) {
            capsMode = CapsMode.Off
            showAlphabetLayout()
        }
        // auto-dismiss when a special key is typed
        if (layoutFlow.value is EnShared.ExtendedCharKeyboard) {
            setLayout(previousLayout ?: lowerCaseLayout)
        } else if (code == '\''.code && isOnSymbolsOrNumbers()) {
            // apostrophe returns to letters immediately, unlike other keys on this screen
            showAlphabetLayout()
        }
        delegateCallback?.onKeyReleased(code)
    }

    override fun onKeyCancelled(code: Int) {
        // Finger left the key bounds — treat as the start of a swipe (or a
        // deliberate tap-cancel). Clean up press state but don't fire the IME
        // release, which is where text actually gets committed.
        val heldKey = heldKeys.remove(code)
        if (heldKey != null) {
            heldKey.cancel()
            return
        }
        if (layoutFlow.value is EnShared.ExtendedCharKeyboard) {
            setLayout(previousLayout ?: lowerCaseLayout)
        }
    }

    override fun onSpecialKeyReleased(key: SpecialKey) {
        val repeatJob = heldSpecialKeys.remove(key)
        // if we were long-pressing, swallow the release
        repeatJob?.apply {
            cancel()
            return
        }
        var consumed = true
        when (key) {
            SpecialKey.UpCase, SpecialKey.DownCase -> {
                capsMode = when (capsMode) {
                    CapsMode.Off -> CapsMode.Single
                    CapsMode.Single, CapsMode.Locked -> CapsMode.Off
                }
                showAlphabetLayout()
            }

            SpecialKey.Numbers -> {
                setLayout(EnShared.NumberLayout)
            }

            SpecialKey.Letters -> {
                showAlphabetLayout()
            }

            SpecialKey.Symbols -> {
                setLayout(EnShared.SymbolsLayout)
            }

            SpecialKey.Emojis -> {
                setLayout(EnShared.EmojiLayout)
            }

            SpecialKey.Space, SpecialKey.Return -> {
                // space/enter returns to letters from symbols/numbers
                if (isOnSymbolsOrNumbers()) {
                    showAlphabetLayout()
                }
                consumed = false
            }

            Close -> {
                if (!layoutFlow.value.isRootLayout) {
                    showAlphabetLayout()
                } else {
                    consumed = false
                }
            }

            else -> {
                consumed = false
            }
        }
        if (!consumed) {
            delegateCallback?.onSpecialKeyReleased(key)
        }
    }

    /** Called by IME after each character to handle system-requested caps. */
    override fun setCapsMode(enabled: Boolean) {
        if (capsMode == CapsMode.Locked) return
        capsMode = if (enabled) CapsMode.Single else CapsMode.Off
        when (layoutFlow.value) {
            // only update the layout if we were already showing letters
            lowerCaseLayout, upperCaseLayout, capsLockedLayout -> showAlphabetLayout()
            else -> {}
        }
    }

    override fun onKeyLongPressed(code: Int) {
        heldKeys[code]?.cancel()
        if (EnShared.extendedCharMapping.containsKey(code)) {
            haptic()
            setLayout(EnShared.ExtendedCharKeyboard(code))
            heldKeys[code] = viewModelScope.launch { }
            return
        }
        delegateCallback?.onKeyLongPressed(code)
        heldKeys[code] = viewModelScope.launch {
            while (isActive) {
                delay(REPEAT_INTERVAL_MS)
                delegateCallback?.onKeyRepeated(code)
            }
        }
    }

    override fun onSpecialKeyLongPressed(key: SpecialKey) {
        heldSpecialKeys[key]?.cancel()
        val allowRepeats = when (key) {
            SpecialKey.UpCase, SpecialKey.DownCase -> {
                capsMode = if (capsMode == CapsMode.Locked) CapsMode.Off else CapsMode.Locked
                heldSpecialKeys[key] = viewModelScope.launch { }
                showAlphabetLayout()
                // don't allow repeats since we switched layouts and the original button is gone
                false
            }

            else -> true
        }
        haptic()
        delegateCallback?.onSpecialKeyLongPressed(key)
        if (allowRepeats) {
            heldSpecialKeys[key] = viewModelScope.launch {
                while (isActive) {
                    delay(REPEAT_INTERVAL_MS)
                    delegateCallback?.onSpecialKeyRepeated(key)
                }
            }
        }
    }

    override fun onSubmitWord(word: CharSequence) {
        delegateCallback?.onSubmitWord("$word ")
    }

    override val overlayMenu = MutableStateFlow<OverlayMenu?>(null)

    override fun showEditMenu() {
        haptic()
        cancelHeldKeys()
        closeOverlayMenu()
        overlayMenu.value = OverlayMenu.Edit
    }

    // open for language specific tweaks to editing
    override fun onEditAction(action: EditAction) {
        haptic()
        closeOverlayMenu()
        delegateCallback?.onEditAction(action)
    }

    override fun showSuggestions(word: String, fetch: suspend () -> List<String>, onPick: (String) -> Unit) {
        haptic()
        cancelHeldKeys()
        closeOverlayMenu()
        pickAction = onPick
        overlayMenu.value = OverlayMenu.PendingSuggestions(word)
        // viewModelScope runs on Main.immediate: suggestions that are already known replace the
        // pending menu before it's ever drawn
        suggestionsJob = viewModelScope.launch {
            val suggestions = try {
                fetch()
            } catch (e: CancellationException) {
                throw e // the menu was closed or replaced; leave it be
            } catch (_: Exception) {
                emptyList()
            }
            if (suggestions.isEmpty()) {
                pickAction = null
                overlayMenu.value = OverlayMenu.Edit
            } else {
                overlayMenu.value = OverlayMenu.Suggestions(word, suggestions)
            }
        }
    }

    override fun onSuggestionPicked(suggestion: String) {
        haptic()
        val pick = pickAction
        closeOverlayMenu()
        pick?.invoke(suggestion)
    }

    private fun closeOverlayMenu() {
        suggestionsJob?.cancel()
        suggestionsJob = null
        overlayMenu.value = null
        pickAction = null
    }

    override fun onBack() {
        when (overlayMenu.value) {
            null -> if (!layoutFlow.value.isRootLayout) showAlphabetLayout()
            else -> closeOverlayMenu()
        }
    }

    override fun onSwipeStarted() {
        if (keyboardOptionsFlow.value.swipeEnabled) {
            swipeActive = true
        }
    }

    override fun onSwipeLayoutReady(
        letters: String,
        cx: FloatArray,
        cy: FloatArray
    ) {
        swipeCallback?.onSwipeLayoutReady(letters, cx, cy)
    }

    override fun onSwipeCompleted(
        x: FloatArray,
        y: FloatArray,
        t: FloatArray
    ): List<SwipeResult> {
        val results = swipeCallback?.onSwipeCompleted(x,y,t) ?: emptyList()
        swipeActive = false
        if (results.isNotEmpty()) {
            swipeCallback?.getWordForResult(results[0])
                ?.let(this::onSubmitWord)
        }
        return results
    }

    override fun getWordForResult(swipeResult: SwipeResult) = swipeCallback?.getWordForResult(swipeResult)

    override fun onCleared() {
        super.onCleared()
        cancelHeldKeys()
        closeOverlayMenu()
    }
}
