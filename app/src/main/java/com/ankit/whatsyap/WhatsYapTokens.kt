package com.ankit.whatsyap

import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * WhatsYap's text size scale. Use these instead of picking sizes by hand so screens
 * share the same steps and headings stand apart from body text.
 */
object WhatsYapTextSize {
    /** Timestamps, helper text under rows. */
    val Caption = 11.sp
    /** Section labels, chips, secondary row text. */
    val Label = 12.sp
    /** Subtitles and dense list text. */
    val BodySmall = 13.sp
    /** Default body and row titles. */
    val Body = 14.sp
    /** Emphasised body, message text. */
    val BodyLarge = 15.sp
    /** Card and sheet titles. */
    val Title = 16.sp
    /** Screen headers. */
    val Headline = 20.sp
}

/**
 * WhatsYap's corner radius scale. Small parts get small radii and big surfaces get
 * big ones, instead of every container sharing one rounded rectangle.
 */
object WhatsYapRadius {
    /** Tiny tags and progress tracks. */
    val XSmall = 4.dp
    /** Thumbnails, small chips. */
    val Small = 8.dp
    /** Buttons, inputs, list tiles. */
    val Medium = 12.dp
    /** Cards and grouped settings. */
    val Large = 16.dp
    /** Floating panels and pills. */
    val XLarge = 20.dp
    /** Large cards and media previews. */
    val XXLarge = 24.dp
    /** Bottom sheets and dialogs. */
    val Sheet = 28.dp
    /** Big hero containers (Material 3 Expressive "extra large increased"). */
    val SheetIncreased = 32.dp
    /** The largest rounded surfaces (Material 3 Expressive "extra extra large"). */
    val Hero = 48.dp
}
