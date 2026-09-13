package com.thelightphone.lp3Keyboard.ui.layout

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.dp
import com.thelightphone.lp3Keyboard.ui.DefaultRow
import com.thelightphone.lp3Keyboard.ui.FinalRow
import com.thelightphone.lp3Keyboard.ui.FirstRow
import com.thelightphone.lp3Keyboard.ui.ICON_KEY_WIDTH_DP
import com.thelightphone.lp3Keyboard.ui.IconKey
import com.thelightphone.lp3Keyboard.ui.Key
import com.thelightphone.lp3Keyboard.ui.KeyboardOptions
import com.thelightphone.lp3Keyboard.ui.LayoutOptions
import com.thelightphone.lp3Keyboard.ui.Lp3KeyboardCallback
import com.thelightphone.lp3Keyboard.ui.Lp3KeyboardSwipeCallback
import com.thelightphone.lp3Keyboard.ui.MEDIUM_KEY_WIDTH_DP
import com.thelightphone.lp3Keyboard.ui.MultiLabelKey
import com.thelightphone.lp3Keyboard.ui.R
import com.thelightphone.lp3Keyboard.ui.SecondRow
import com.thelightphone.lp3Keyboard.ui.SpecialKey
import com.thelightphone.lp3Keyboard.ui.ThirdRow
import com.thelightphone.lp3Keyboard.ui.viewmodel.BeAzertyLp3KeyboardViewModel
import com.thelightphone.lp3Keyboard.ui.viewmodel.EnColemakLp3KeyboardViewModel
import com.thelightphone.lp3Keyboard.ui.viewmodel.EnQwertyLp3KeyboardViewModel
import com.thelightphone.lp3Keyboard.ui.viewmodel.FrAzertyLp3KeyboardViewModel
import com.thelightphone.lp3Keyboard.ui.viewmodel.Lp3KeyboardViewModel
import com.thelightphone.lp3Keyboard.ui.viewmodel.Lp3RepeatableKeyboardCallback
import com.thelightphone.lp3Keyboard.ui.viewmodel.ZhuyinLp3KeyboardViewModel
import com.thelightphone.lp3Keyboard.ui.viewmodel.defaultEmojis
import com.thelightphone.lp3Keyboard.ui.zhuyin.CandidateSource
import com.thelightphone.lp3Keyboard.ui.zhuyin.StubCandidateSource
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale

enum class LayoutRegistryItem(
    val locale: Locale,
    val variant: String,
    val label: String
) {
    EnQwerty(Locale.ENGLISH, "qwerty", "QWERTY (English)"),
    EnColemak(Locale.ENGLISH, "colemak", "Colemak (English)"),
    FrAzerty(Locale.FRENCH, "azerty", "AZERTY (French)"),
    BeAzerty(Locale("nl", "BE"), "azerty", "AZERTY (Belgium)"),
    Zhuyin(Locale("zh", "TW"), "bopomofo", "注音 (Bopomofo)")
    ;

    val uniqueId: String = "${locale}_$variant"
}

fun <SwipeResultType> LayoutRegistryItem.buildRootViewModel(
    passedCallback: Lp3RepeatableKeyboardCallback,
    swipeCallback: Lp3KeyboardSwipeCallback<SwipeResultType>,
    haptic: () -> Unit = {},
    optionsForLayout: (Layout) -> LayoutOptions = {
        LayoutOptions(
            displayCloseButton = true
        )
    },
    // e.g. from ContentResolver.keyboardOptions(), the user's keyboard settings
    keyboardOptionsFlow: StateFlow<KeyboardOptions> = MutableStateFlow(
        KeyboardOptions(
            defaultEmojis,
            displayReturn = true,
            displayVoice = true,
            enableKeyAnimation = true,
            swipeEnabled = false
        )
    ),
    // Candidate data for layouts that compose (currently 注音). The default stub
    // needs no assets; a host that ships or fetches a dictionary injects its own.
    candidateSource: CandidateSource = StubCandidateSource()
): Lp3KeyboardViewModel<SwipeResultType> {
    return when (this) {
        LayoutRegistryItem.EnQwerty -> EnQwertyLp3KeyboardViewModel(
            passedCallback,
            swipeCallback,
            haptic,
            optionsForLayout,
            keyboardOptionsFlow
        )

        LayoutRegistryItem.EnColemak -> EnColemakLp3KeyboardViewModel(
            passedCallback,
            swipeCallback,
            haptic,
            optionsForLayout,
            keyboardOptionsFlow
        )

        LayoutRegistryItem.FrAzerty -> FrAzertyLp3KeyboardViewModel(
            passedCallback,
            swipeCallback,
            haptic,
            optionsForLayout,
            keyboardOptionsFlow
        )

        LayoutRegistryItem.BeAzerty -> BeAzertyLp3KeyboardViewModel(
            passedCallback,
            swipeCallback,
            haptic,
            optionsForLayout,
            keyboardOptionsFlow
        )

        LayoutRegistryItem.Zhuyin -> ZhuyinLp3KeyboardViewModel(
            passedCallback,
            swipeCallback,
            haptic,
            candidateSource,
            optionsForLayout,
            keyboardOptionsFlow
        )
    }
}

interface SwipeConfig {
    fun deriveLayout(): Triple<String, FloatArray, FloatArray>?
    fun report(code: Int, bounds: Rect)
    fun letterBoundsRect(): Rect?
    val boundsFlow: Flow<Int>
}

sealed interface Layout {
    @Composable
    fun ColumnScope.Render(options: KeyboardOptions, callback: Lp3KeyboardCallback)
    val isRootLayout: Boolean
        get() = false

    val swipeConfig: SwipeConfig?
        get() = null
}