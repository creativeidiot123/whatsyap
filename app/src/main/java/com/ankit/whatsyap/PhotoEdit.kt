package com.ankit.whatsyap

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import kotlin.math.abs
import kotlin.math.roundToInt

/** Every place in an edit is a share of the turned picture, so it fits a preview and the full size alike. */
internal data class Spot(val x: Float, val y: Float)
internal data class Stroke(val color: Int, val width: Float, val points: List<Spot>)
internal data class Label(val text: String, val color: Int, val at: Spot, val size: Float = .07f, val angle: Float = 0f)

internal data class Crop(val left: Float = 0f, val top: Float = 0f, val right: Float = 1f, val bottom: Float = 1f) {
    val width get() = right - left
    val height get() = bottom - top

    /** -1 moves the left or top side, 1 the right or bottom one, and 0 0 the whole frame. */
    fun drag(sideX: Int, sideY: Int, dx: Float, dy: Float, ratio: Float? = null): Crop {
        if (sideX == 0 && sideY == 0) {
            val x = dx.coerceIn(-left, 1 - right)
            val y = dy.coerceIn(-top, 1 - bottom)
            return Crop(left + x, top + y, right + x, bottom + y)
        }
        if (ratio == null) return copy(
            left = if (sideX < 0) (left + dx).coerceIn(0f, right - MIN) else left,
            right = if (sideX > 0) (right + dx).coerceIn(left + MIN, 1f) else right,
            top = if (sideY < 0) (top + dy).coerceIn(0f, bottom - MIN) else top,
            bottom = if (sideY > 0) (bottom + dy).coerceIn(top + MIN, 1f) else bottom)
        // With a fixed shape the opposite corner stays where it is.
        val fromX = if (sideX == 0) -1 else sideX
        val fromY = if (sideY == 0) 1 else sideY
        val roomX = if (fromX < 0) right else 1 - left
        val roomY = if (fromY < 0) bottom else 1 - top
        val grown = if (sideX != 0) width + dx * sideX else (height + dy * sideY) * ratio
        val least = MIN * maxOf(1f, ratio)
        val most = minOf(roomX, roomY * ratio)
        val w = grown.coerceIn(minOf(least, most), most)
        val h = w / ratio
        return Crop(if (fromX < 0) right - w else left, if (fromY < 0) bottom - h else top,
            if (fromX < 0) right else left + w, if (fromY < 0) bottom else top + h)
    }

    companion object {
        const val MIN = .1f
        /** The largest centred frame with this width for each unit of height, both as shares. */
        fun centred(ratio: Float): Crop {
            val w = minOf(1f, ratio)
            val h = w / ratio
            return Crop((1 - w) / 2, (1 - h) / 2, (1 + w) / 2, (1 + h) / 2)
        }
    }
}

internal enum class PhotoFilter(val title: Int, private val values: FloatArray?) {
    None(R.string.filter_none, null),
    Vivid(R.string.filter_vivid, saturated(1.45f)),
    Warm(R.string.filter_warm, floatArrayOf(1.12f, 0f, 0f, 0f, 8f, 0f, 1.02f, 0f, 0f, 2f, 0f, 0f, .86f, 0f, 0f, 0f, 0f, 0f, 1f, 0f)),
    Cool(R.string.filter_cool, floatArrayOf(.88f, 0f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 2f, 0f, 0f, 1.14f, 0f, 8f, 0f, 0f, 0f, 1f, 0f)),
    Faded(R.string.filter_faded, floatArrayOf(.82f, 0f, 0f, 0f, 34f, 0f, .82f, 0f, 0f, 34f, 0f, 0f, .82f, 0f, 34f, 0f, 0f, 0f, 1f, 0f)),
    Mono(R.string.filter_mono, saturated(0f)),
    Sepia(R.string.filter_sepia, floatArrayOf(.393f, .769f, .189f, 0f, 0f, .349f, .686f, .168f, 0f, 0f, .272f, .534f, .131f, 0f, 0f, 0f, 0f, 0f, 1f, 0f));

    val effect get() = values?.let { ColorMatrixColorFilter(ColorMatrix(it)) }
}

private fun saturated(amount: Float) = ColorMatrix().apply { setSaturation(amount) }.array

/** One state of the editor. Undo is simply the state before it. */
internal data class PhotoEdit(
    val turns: Int = 0,
    val crop: Crop = Crop(),
    val strokes: List<Stroke> = emptyList(),
    val labels: List<Label> = emptyList(),
    val filter: PhotoFilter = PhotoFilter.None,
) {
    fun width(source: Bitmap) = if (turns % 2 == 0) source.width else source.height
    fun height(source: Bitmap) = if (turns % 2 == 0) source.height else source.width

    /** A quarter turn to the right. What was drawn turns along. */
    fun turned(): PhotoEdit {
        fun turn(spot: Spot) = Spot(1 - spot.y, spot.x)
        return copy(turns = (turns + 1) % 4, crop = Crop(1 - crop.bottom, crop.left, 1 - crop.top, crop.right),
            strokes = strokes.map { it.copy(points = it.points.map(::turn)) },
            labels = labels.map { it.copy(at = turn(it.at), angle = it.angle + 90) })
    }

    /** Draws the turned picture and all that is on it, with one unit for each of its pixels. */
    fun draw(canvas: Canvas, source: Bitmap) {
        val w = width(source).toFloat()
        val h = height(source).toFloat()
        val place = Matrix().apply {
            postTranslate(-source.width / 2f, -source.height / 2f)
            postRotate(turns * 90f)
            postTranslate(w / 2, h / 2)
        }
        canvas.drawBitmap(source, place, Paint(Paint.FILTER_BITMAP_FLAG).apply { colorFilter = filter.effect })
        val side = maxOf(w, h)
        val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
        for (stroke in strokes) {
            val first = stroke.points.firstOrNull() ?: continue
            pen.color = stroke.color
            pen.strokeWidth = stroke.width * side
            val path = Path().apply { moveTo(first.x * w, first.y * h) }
            stroke.points.zipWithNext { a, b -> path.quadTo(a.x * w, a.y * h, (a.x + b.x) / 2 * w, (a.y + b.y) / 2 * h) }
            stroke.points.last().let { path.lineTo(it.x * w + .01f, it.y * h) } // A dot is a line too.
            canvas.drawPath(path, pen)
        }
        for (label in labels) {
            val ink = ink(label.size * side)
            val lines = label.text.split('\n')
            val step = ink.fontSpacing
            canvas.save()
            canvas.rotate(label.angle, label.at.x * w, label.at.y * h)
            lines.forEachIndexed { index, line ->
                val y = label.at.y * h + (index - (lines.size - 1) / 2f) * step - (ink.ascent() + ink.descent()) / 2
                // A thin edge keeps words readable on any picture.
                ink.style = Paint.Style.STROKE
                ink.strokeWidth = label.size * side * .08f
                ink.color = if (luminance(label.color) > .5f) 0xB0000000.toInt() else 0xB0FFFFFF.toInt()
                canvas.drawText(line, label.at.x * w, y, ink)
                ink.style = Paint.Style.FILL
                ink.color = label.color
                canvas.drawText(line, label.at.x * w, y, ink)
            }
            canvas.restore()
        }
    }

    /** The label under a finger, if any. The last one drawn is on top. */
    fun labelAt(spot: Spot, source: Bitmap): Int {
        val w = width(source).toFloat()
        val h = height(source).toFloat()
        val side = maxOf(w, h)
        return labels.indexOfLast { label ->
            val ink = ink(label.size * side)
            val lines = label.text.split('\n')
            val pad = side * .02f
            val turn = Math.toRadians(-label.angle.toDouble())
            val dx = (spot.x - label.at.x) * w
            val dy = (spot.y - label.at.y) * h
            val x = dx * Math.cos(turn) - dy * Math.sin(turn)
            val y = dx * Math.sin(turn) + dy * Math.cos(turn)
            abs(x) <= lines.maxOf(ink::measureText) / 2 + pad && abs(y) <= lines.size * ink.fontSpacing / 2 + pad
        }
    }

    fun render(source: Bitmap): Bitmap {
        val w = width(source)
        val h = height(source)
        val out = Bitmap.createBitmap((crop.width * w).roundToInt().coerceAtLeast(1), (crop.height * h).roundToInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        draw(Canvas(out).apply { translate(-crop.left * w, -crop.top * h) }, source)
        return out
    }

    private fun ink(size: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = size
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        strokeJoin = Paint.Join.ROUND
    }
}

private fun luminance(color: Int) = android.graphics.Color.luminance(color)
