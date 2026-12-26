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
import java.nio.ByteBuffer
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

// WhatsYap's bundled pattern only. The preview has no custom wallpaper store.
@Composable
internal fun ChatWallpaper() {
    val colors = LocalWaColors.current
    val context = LocalContext.current.applicationContext
    val brush by produceState<ShaderBrush?>(null) {
        value = withContext(Dispatchers.Default) { ChatDoodleImage.load(context) }
    }
    Canvas(Modifier.fillMaxSize()) {
        brush?.let { drawRect(it, alpha = colors.doodleTintAlpha, colorFilter = ColorFilter.tint(colors.doodleColor)) }
    }
}

/** The pattern, redrawn once per screen density in the screen's own pixels, so nothing stretches it afterwards. */
private object ChatDoodleImage {
    private const val ASSET_PATH = "chat_doodle.png"
    private const val TARGET_WIDTH_DP = 400f
    private var made: Pair<Int, ShaderBrush>? = null

    @Synchronized
    fun load(context: Context): ShaderBrush? {
        val dm = context.resources.displayMetrics
        made?.takeIf { it.first == dm.densityDpi }?.let { return it.second }
        val src = context.assets.open(ASSET_PATH).use(BitmapFactory::decodeStream) ?: return null
        val w = src.width
        val h = src.height
        val px = IntArray(w * h)
        src.getPixels(px, 0, w, 0, 0, w, h)
        src.recycle()
        val baseScale = TARGET_WIDTH_DP * dm.density / w
        // Cover portrait phone screens edge-to-edge without tiling seams while keeping icon scale
        // consistent on wide tablets/landscape and stable across IME keyboard animations.
        val scale = max(dm.widthPixels / w.toFloat(), dm.heightPixels / h.toFloat()).coerceIn(baseScale * 0.85f, baseScale * 1.25f)
        val outW = (w * scale).roundToInt()
        val outH = (h * scale).roundToInt()
        val bitmap = Bitmap.createBitmap(outW, outH, Bitmap.Config.ALPHA_8)
        val lines = enlargeLines(ByteArray(px.size) { (px[it] and 0xFF).toByte() }, w, h, outW, outH, bitmap.rowBytes)
        bitmap.copyPixelsFromBuffer(ByteBuffer.wrap(lines))
        bitmap.prepareToDraw()
        val shader = ImageShader(bitmap.asImageBitmap(), TileMode.Repeated, TileMode.Repeated)
        val offset = ((dm.widthPixels - outW) / 2).coerceAtMost(0)
        if (offset != 0) shader.setLocalMatrix(Matrix().apply { setTranslate(offset.toFloat(), 0f) })
        return ShaderBrush(shader).also { made = dm.densityDpi to it }
    }
}

/**
 * Enlarges white line art on black and keeps its edges one pixel wide. Plain enlarging spreads each edge over as many
 * pixels as the picture grows. Here a smooth curve through the source finds where the edge runs, and how far a
 * pixel lies from it decides its shade.
 */
internal fun enlargeLines(source: ByteArray, w: Int, h: Int, outW: Int, outH: Int, stride: Int = outW): ByteArray {
    val (columns, across) = curveWeights(w, outW)
    val (rows, down) = curveWeights(h, outH)
    val wide = FloatArray(outW * h)
    for (y in 0 until h) for (x in 0 until outW) {
        var sum = 0f
        for (k in 0..3) sum += (source[y * w + columns[x * 4 + k]].toInt() and 0xFF) * across[x * 4 + k]
        wide[y * outW + x] = sum
    }
    val smooth = Array(3) { FloatArray(outW) }
    fun row(y: Int, into: FloatArray) {
        val at = y.coerceIn(0, outH - 1) * 4
        for (x in 0 until outW) {
            var sum = 0f
            for (k in 0..3) sum += wide[rows[at + k] * outW + x] * down[at + k]
            into[x] = sum
        }
    }
    row(0, smooth[1])
    row(1, smooth[2])
    smooth[1].copyInto(smooth[0])
    // A slope below this is flat ground, not an edge.
    val flat = 255f * w / outW * 0.12f
    val out = ByteArray(stride * outH)
    for (y in 0 until outH) {
        val (above, here, below) = smooth
        for (x in 0 until outW) {
            val dx = (here[minOf(x + 1, outW - 1)] - here[max(x - 1, 0)]) / 2
            val dy = (below[x] - above[x]) / 2
            val slope = max(sqrt(dx * dx + dy * dy), flat)
            out[y * stride + x] = (((here[x] - 127.5f) / slope + 0.5f).coerceIn(0f, 1f) * 255f).roundToInt().toByte()
        }
        smooth[0] = here
        smooth[1] = below
        smooth[2] = above
        row(y + 2, smooth[2])
    }
    return out
}

/** For every target pixel, the four source pixels around it and their share of a Catmull-Rom curve. */
private fun curveWeights(from: Int, to: Int): Pair<IntArray, FloatArray> {
    val index = IntArray(to * 4)
    val share = FloatArray(to * 4)
    for (i in 0 until to) {
        val at = (i + 0.5f) * from / to - 0.5f
        val base = floor(at).toInt()
        val t = at - base
        for (k in 0..3) index[i * 4 + k] = (base - 1 + k).coerceIn(0, from - 1)
        share[i * 4] = ((-t + 2) * t - 1) * t / 2
        share[i * 4 + 1] = ((3 * t - 5) * t * t + 2) / 2
        share[i * 4 + 2] = ((-3 * t + 4) * t + 1) * t / 2
        share[i * 4 + 3] = (t - 1) * t * t / 2
    }
    return index to share
}
