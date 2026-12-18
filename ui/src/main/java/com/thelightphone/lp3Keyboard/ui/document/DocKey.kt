package com.thelightphone.lp3Keyboard.ui.document

import android.os.Parcelable
import kotlinx.parcelize.Parcelize

// Parcelable because a LazyColumn key must be storable in a Bundle.
sealed interface DocKey : Parcelable {

    /** row [indexInBlock] of block [blockId], counting from 0 at the block's start (not its index in the whole list) */
    @Parcelize
    data class Row(val blockId: Long, val indexInBlock: Int) : DocKey

    /** the placeholder for gap [gapId] */
    @Parcelize
    data class Gap(val gapId: Long) : DocKey
}