package com.thelightphone.lp3Keyboard.ui.layout

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.RowScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.thelightphone.lp3Keyboard.ui.DefaultRow
import com.thelightphone.lp3Keyboard.ui.FinalRow
import com.thelightphone.lp3Keyboard.ui.Key
import com.thelightphone.lp3Keyboard.ui.KeyboardOptions
import com.thelightphone.lp3Keyboard.ui.Lp3KeyboardCallback
import com.thelightphone.lp3Keyboard.ui.MultiLabelKey
import com.thelightphone.lp3Keyboard.ui.STANDARD_ROW_HEIGHT_DP
import com.thelightphone.lp3Keyboard.ui.SpecialKey

// Full-width punctuation for 注音, opened by the "，" key. A tap types one mark
// and returns to ZhuyinLayout; "，" goes back without typing, "EN" to English. A page rather
// than a long-press popup: on the narrow Zhuyin keys a held finger drifts off
// the key, which cancelled the popup on a real LP3.
private val ROWS = listOf(
    "，。、？！：；",
    "「」『』（）",
    "…—～・《》",
)

object ZhuyinPunctuationLayout : Layout {
    @Composable
    override fun ColumnScope.Render(
        options: KeyboardOptions,
        callback: Lp3KeyboardCallback
    ) {
        @Composable
        fun RowScope.marks(chars: String) {
            for (char in chars) {
                Key(
                    char.code, callback, swipeConfig = null,
                    enableKeyAnimation = options.enableKeyAnimation,
                    width = 46.dp, textSize = 22.sp
                )
            }
        }
        DefaultRow { marks(ROWS[0]) }
        DefaultRow { marks(ROWS[1]) }
        RowWithBackspace(STANDARD_ROW_HEIGHT_DP.dp, options, callback) { marks(ROWS[2]) }
        FinalRow(options, callback, emojiSlot = { PunctuationKey(options, callback) }) {
            MultiLabelKey("EN", SpecialKey.Letters, callback, options.enableKeyAnimation)
        }
    }
}
