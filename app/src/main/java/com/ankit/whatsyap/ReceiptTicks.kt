package com.ankit.whatsyap

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** Receipt progress, from waiting to send through to read. */
enum class ReceiptLevel { PENDING, SENT, DELIVERED, READ }

fun receiptLevelOf(status: String): ReceiptLevel = when (status.uppercase()) {
    "READ", "PLAYED" -> ReceiptLevel.READ
    "DELIVERED" -> ReceiptLevel.DELIVERED
    "SENT", "LOCAL_SENT" -> ReceiptLevel.SENT
    else -> ReceiptLevel.PENDING
}

/** Square = pending, one dot = sent, two dots = delivered, filled dots = read. */
@Composable
fun ReceiptGlyph(
    level: ReceiptLevel,
    tint: Color,
    description: String,
    modifier: Modifier = Modifier
) {
    Canvas(
        modifier = modifier
            .size(width = 17.dp, height = 11.5.dp)
            .semantics { contentDescription = description }
    ) {
        if (level == ReceiptLevel.PENDING) {
            drawPendingSquare(tint)
            return@Canvas
        }
        val marks = if (level == ReceiptLevel.SENT) 1 else 2
        drawDots(marks, tint, filled = level == ReceiptLevel.READ)
    }
}

/** The Dots style's "waiting to send" mark: a small hollow square where the first dot will be. */
private fun DrawScope.drawPendingSquare(tint: Color) {
    val side = 4.6.dp.toPx()
    val w = 1.2.dp.toPx()
    drawRoundRect(
        color = tint,
        topLeft = Offset(size.width - side - 0.5.dp.toPx(), (size.height - side) / 2f),
        size = Size(side, side),
        cornerRadius = CornerRadius(0.8.dp.toPx()),
        style = Stroke(width = w)
    )
}

private fun DrawScope.drawDots(marks: Int, tint: Color, filled: Boolean) {
    val r = 2.3.dp.toPx()
    val gap = 2.2.dp.toPx()
    val cy = size.height / 2f
    var cx = size.width - r - 0.5.dp.toPx()
    repeat(marks) {
        drawCircle(
            tint,
            radius = r,
            center = Offset(cx, cy),
            style = if (filled) Fill else Stroke(width = 1.2.dp.toPx())
        )
        cx -= r * 2f + gap
    }
}
