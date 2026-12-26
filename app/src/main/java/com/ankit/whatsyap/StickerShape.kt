@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.ankit.whatsyap

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialShapes
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.graphics.shapes.RoundedPolygon
import androidx.graphics.shapes.toPath

/** What a new sticker is cut into, from Material's own shapes. */
internal enum class StickerShape(val title: Int, val icon: ImageVector, private val outline: () -> RoundedPolygon) {
    Square(R.string.shape_square, Icons.Rounded.Square, { MaterialShapes.Square }),
    Circle(R.string.shape_circle, Icons.Rounded.Circle, { MaterialShapes.Circle }),
    Cookie(R.string.shape_cookie, Icons.Rounded.Cookie, { MaterialShapes.Cookie9Sided }),
    Clover(R.string.shape_clover, Icons.Rounded.LocalFlorist, { MaterialShapes.Clover4Leaf }),
    Heart(R.string.shape_heart, Icons.Rounded.Favorite, { MaterialShapes.Heart });

    fun cut(picture: Bitmap): Bitmap {
        val side = STICKER_SIDE.toFloat()
        val out = Bitmap.createBitmap(STICKER_SIDE, STICKER_SIDE, Bitmap.Config.ARGB_8888)
        val soft = if (picture.config == Bitmap.Config.HARDWARE) picture.copy(Bitmap.Config.ARGB_8888, false) else picture
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        paint.shader = BitmapShader(soft, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            setLocalMatrix(Matrix().apply { setScale(side / soft.width, side / soft.height) })
        }
        // Material shapes are drawn in a square with sides of one.
        val path = outline().toPath().apply { transform(Matrix().apply { setScale(side, side) }) }
        Canvas(out).drawPath(path, paint)
        return out
    }
}
