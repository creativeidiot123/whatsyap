package com.ankit.whatsyap

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max

// WhatsYap's bundled pattern only. The preview has no custom wallpaper store.
@Composable
internal fun ChatWallpaper() {
    val colors = LocalWaColors.current
    val context = LocalContext.current.applicationContext
    val argb = colors.doodleColor.toArgb()
    val brush by produceState<ShaderBrush?>(null, argb) {
        value = withContext(Dispatchers.Default) { ChatDoodleImage.load(context, argb) }
    }
    Canvas(Modifier.fillMaxSize()) {
        brush?.let { drawRect(it, alpha = colors.doodleTintAlpha) }
    }
}

private object ChatDoodleImage {
    private const val ASSET_PATH = "chat_doodle.png"
    private const val TARGET_WIDTH_DP = 400f
    private var mask: DoodleMask? = null

    @Synchronized
    fun load(context: Context, argb: Int): ShaderBrush? {
        val current = mask ?: decodeMask(context)?.also { mask = it }
        return current?.brushFor(argb)
    }

    private fun decodeMask(context: Context): DoodleMask? {
        val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
        val src = context.assets.open(ASSET_PATH).use { BitmapFactory.decodeStream(it, null, opts) } ?: return null
        val w = src.width
        val h = src.height
        val px = IntArray(w * h)
        src.getPixels(px, 0, w, 0, 0, w, h)
        src.recycle()
        // Brightness times opacity becomes the line coverage, kept at native resolution so thin
        // strokes aren't dimmed by CPU downscaling before tinting.
        val alpha = ByteArray(w * h)
        for (i in px.indices) {
            val c = px[i]
            val a = (c ushr 24) and 0xFF
            val lum = max(max((c shr 16) and 0xFF, (c shr 8) and 0xFF), c and 0xFF)
            alpha[i] = (a * lum / 255).toByte()
        }
        val dm = context.resources.displayMetrics
        val baseScale = (TARGET_WIDTH_DP * dm.density) / w.toFloat()
        val coverScale = max(dm.widthPixels / w.toFloat(), dm.heightPixels / h.toFloat())
        // Cover portrait phone screens edge-to-edge without tiling seams while keeping icon scale
        // consistent on wide tablets/landscape and stable across IME keyboard animations.
        val scale = coverScale.coerceIn(baseScale * 0.85f, baseScale * 1.25f)
        val offsetX = if (w * scale > dm.widthPixels) (dm.widthPixels - w * scale) * 0.5f else 0f
        return DoodleMask(alpha = alpha, width = w, height = h, scale = scale, offsetX = offsetX)
    }
}

private class DoodleMask(
    private val alpha: ByteArray,
    private val width: Int,
    private val height: Int,
    private val scale: Float,
    private val offsetX: Float
) {
    private val brushes = android.util.LruCache<Int, ShaderBrush>(2)

    fun brushFor(argb: Int): ShaderBrush =
        brushes.get(argb) ?: buildBrush(argb).also { brushes.put(argb, it) }

    private fun buildBrush(argb: Int): ShaderBrush {
        val rgb = argb and 0x00FFFFFF
        val px = IntArray(width * height) { i ->
            ((alpha[i].toInt() and 0xFF) shl 24) or rgb
        }
        val bmp = Bitmap.createBitmap(px, width, height, Bitmap.Config.ARGB_8888)
        bmp.prepareToDraw()
        val shader = ImageShader(bmp.asImageBitmap(), TileMode.Repeated, TileMode.Repeated)
        if (scale != 1f || offsetX != 0f) {
            shader.setLocalMatrix(Matrix().apply {
                setScale(scale, scale)
                if (offsetX != 0f) postTranslate(offsetX, 0f)
            })
        }
        return ShaderBrush(shader)
    }
}
