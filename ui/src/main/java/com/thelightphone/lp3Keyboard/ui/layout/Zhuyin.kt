package com.thelightphone.lp3Keyboard.ui.layout

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.thelightphone.lp3Keyboard.ui.BackspaceKey
import com.thelightphone.lp3Keyboard.ui.DefaultRow
import com.thelightphone.lp3Keyboard.ui.FinalRow
import com.thelightphone.lp3Keyboard.ui.ICON_KEY_WIDTH_DP
import com.thelightphone.lp3Keyboard.ui.Key
import com.thelightphone.lp3Keyboard.ui.KeyboardOptions
import com.thelightphone.lp3Keyboard.ui.Lp3KeyboardCallback
import com.thelightphone.lp3Keyboard.ui.MultiLabelKey
import com.thelightphone.lp3Keyboard.ui.STANDARD_KEY_WIDTH_DP
import com.thelightphone.lp3Keyboard.ui.SpecialKey
import com.thelightphone.lp3Keyboard.ui.THIRD_ROW_WIDTH_DP

// Standard MOE bopomofo layout (the default on most Windows/macOS/phone 注音
// IMEs), on the same four QWERTY-shaped rows as EnQwerty.kt so it's familiar to
// Taiwanese typists:
//   number row (11): ㄅㄉˇˋㄓˊ˙ㄚㄞㄢㄦ
//   qwertyuiop  (10): ㄆㄊㄍㄐㄔㄗㄧㄛㄟㄣ
//   asdfghjkl    (9): ㄇㄋㄎㄑㄕㄖㄨㄜㄠ
//   zxcvbnm+;,./(11): ㄈㄌㄏㄒㄘㄙㄩㄤㄝㄡㄥ
// Symbol/tone keys feed the composer (see ZhuyinLp3KeyboardViewModel) rather
// than committing directly; the "EN" key switches to the English alphabet
// layout, and long-pressing "123" there comes back here.
//
// Shared keys sit where the English layouts put them: backspace exactly over
// the English one, "EN" in the "123" place, and "，" (full-width punctuation,
// see ZhuyinPunctuationLayout) in the emoji key's place.

// Four 11-key rows plus the final row must fit the fixed keyboard height
// (LP3_KEYBOARD_HEIGHT_DP: 4dp top padding, 26dp final row), so rows are
// shorter than the 44dp English rows and keys narrower than 35dp.
private const val ZHUYIN_ROW_HEIGHT_DP = 33
private const val ZHUYIN_KEY_TEXT_SP = 16

// Same width as the emoji key, so space/return/voice don't move.
private const val EMOJI_SLOT_WIDTH_DP = STANDARD_KEY_WIDTH_DP + 12

/** Right margin that puts a row's last key under the English backspace. */
@Composable
internal fun englishBackspaceEndPadding(): Dp {
    val screen = LocalConfiguration.current.screenWidthDp
    return ((screen - THIRD_ROW_WIDTH_DP) / 2f).coerceAtLeast(0f).dp
}

/** A row ending in a backspace aligned with the English one. */
@Composable
internal fun ColumnScope.RowWithBackspace(
    height: Dp,
    options: KeyboardOptions,
    callback: Lp3KeyboardCallback,
    keys: @Composable RowScope.() -> Unit
) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(height)
            .padding(end = englishBackspaceEndPadding()),
        horizontalArrangement = Arrangement.End
    ) {
        keys()
        BackspaceKey(callback, options.enableKeyAnimation, rowHeight = height)
    }
}

/** "，" in the emoji key's place: opens or closes the punctuation page. */
@Composable
internal fun RowScope.PunctuationKey(options: KeyboardOptions, callback: Lp3KeyboardCallback) {
    MultiLabelKey(
        "，", SpecialKey.Symbols, callback, options.enableKeyAnimation,
        width = EMOJI_SLOT_WIDTH_DP.dp
    )
}

object ZhuyinLayout : Layout {
    override val isRootLayout: Boolean
        get() = true

    @Composable
    override fun ColumnScope.Render(
        options: KeyboardOptions,
        callback: Lp3KeyboardCallback
    ) {
        val screen = LocalConfiguration.current.screenWidthDp.toFloat()
        val keyDp = minOf(STANDARD_KEY_WIDTH_DP.toFloat(), (screen - 4f) / 11f)
        // The last row shares what the aligned backspace leaves.
        val lastKeyDp = minOf(
            STANDARD_KEY_WIDTH_DP.toFloat(),
            (screen - 2f - englishBackspaceEndPadding().value - ICON_KEY_WIDTH_DP) / 11f
        )
        val rowHeight = ZHUYIN_ROW_HEIGHT_DP.dp

        @Composable
        fun RowScope.keys(chars: String, width: Float) {
            for (char in chars) {
                Key(
                    char.code, callback, swipeConfig = null,
                    enableKeyAnimation = options.enableKeyAnimation,
                    width = width.dp, textSize = ZHUYIN_KEY_TEXT_SP.sp
                )
            }
        }

        DefaultRow(height = rowHeight) { keys("ㄅㄉˇˋㄓˊ˙ㄚㄞㄢㄦ", keyDp) }
        DefaultRow(height = rowHeight) { keys("ㄆㄊㄍㄐㄔㄗㄧㄛㄟㄣ", keyDp) }
        DefaultRow(height = rowHeight) { keys("ㄇㄋㄎㄑㄕㄖㄨㄜㄠ", keyDp) }
        RowWithBackspace(rowHeight, options, callback) { keys("ㄈㄌㄏㄒㄘㄙㄩㄤㄝㄡㄥ", lastKeyDp) }
        FinalRow(options, callback, emojiSlot = { PunctuationKey(options, callback) }) {
            MultiLabelKey("EN", SpecialKey.Letters, callback, options.enableKeyAnimation)
        }
    }
}
