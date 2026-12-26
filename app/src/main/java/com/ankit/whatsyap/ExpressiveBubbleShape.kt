package com.ankit.whatsyap

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.Dp
import com.ankit.whatsyap.WhatsYapRadius

/** The four corner sizes of a bubble, start/end following the layout direction. */
data class BubbleCorners(val topStart: Dp, val topEnd: Dp, val bottomEnd: Dp, val bottomStart: Dp) {
    fun toShape(): RoundedCornerShape =
        RoundedCornerShape(topStart = topStart, topEnd = topEnd, bottomEnd = bottomEnd, bottomStart = bottomStart)
}

/** Joined corners stay on the sender's side of a run of messages. */
fun expressiveBubbleCorners(
    isFromMe: Boolean,
    isFirstInCluster: Boolean,
    isLastInCluster: Boolean
): BubbleCorners {
    val outer = WhatsYapRadius.XLarge
    val senderTop = if (isFirstInCluster) outer else WhatsYapRadius.XSmall
    val senderBottom = if (isLastInCluster) outer else WhatsYapRadius.XSmall
    return if (isFromMe) {
        BubbleCorners(topStart = outer, topEnd = senderTop, bottomEnd = senderBottom, bottomStart = outer)
    } else {
        BubbleCorners(topStart = senderTop, topEnd = outer, bottomEnd = outer, bottomStart = senderBottom)
    }
}
