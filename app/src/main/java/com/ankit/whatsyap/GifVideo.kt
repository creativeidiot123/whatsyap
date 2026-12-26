package com.ankit.whatsyap

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Movie
import android.media.*
import java.io.File
import kotlin.math.roundToInt
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal const val GIF_SECONDS = 15
private const val STEP_MS = 66
private const val WAIT_US = 10_000L

/** Encoders are only sure to take sides that are a multiple of 16. */
internal fun gifSize(width: Int, height: Int): Pair<Int, Int> {
    val scale = minOf(1f, 480f / maxOf(width, height))
    fun side(value: Int) = (value * scale / 16).roundToInt().coerceAtLeast(4) * 16
    return side(width) to side(height)
}

/**
 * WhatsApp has no GIF files, only short silent videos. This replaces the GIF with one.
 * Frames are handed to the encoder one by one, so every one gets its exact time.
 */
@Suppress("DEPRECATION") // Movie is the only GIF reader that can show a chosen moment.
internal suspend fun gifToVideo(source: File) {
    val movie = requireNotNull(Movie.decodeFile(source.path))
    val length = movie.duration().coerceAtMost(GIF_SECONDS * 1000)
    require(length > 0 && movie.width() > 0 && movie.height() > 0) // A still picture has no length.
    val (width, height) = gifSize(movie.width(), movie.height())
    val target = File(source.path + ".mp4")
    val frame = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(frame).apply { scale(width.toFloat() / movie.width(), height.toFloat() / movie.height()) }
    val pixels = IntArray(width * height)
    val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
    try {
        val muxer = MediaMuxer(target.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var track = -1
        try {
            codec.configure(MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
                setInteger(MediaFormat.KEY_BIT_RATE, (width * height * 6).coerceIn(300_000, 1_500_000))
                setInteger(MediaFormat.KEY_FRAME_RATE, 1000 / STEP_MS)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            val info = MediaCodec.BufferInfo()
            var at = 0
            var fed = false
            while (true) {
                currentCoroutineContext().ensureActive()
                val input = if (fed) -1 else codec.dequeueInputBuffer(WAIT_US)
                if (input >= 0) {
                    fed = at >= length
                    if (!fed) {
                        canvas.drawColor(Color.WHITE)
                        movie.setTime(at)
                        movie.draw(canvas, 0f, 0f)
                        frame.getPixels(pixels, 0, width, 0, 0, width, height)
                        fill(requireNotNull(codec.getInputImage(input)), pixels, width, height)
                    }
                    codec.queueInputBuffer(input, 0, if (fed) 0 else width * height * 3 / 2, at * 1000L,
                        if (fed) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                    at += STEP_MS
                }
                val output = codec.dequeueOutputBuffer(info, if (fed) WAIT_US else 0)
                if (output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    track = muxer.addTrack(codec.outputFormat)
                    muxer.start()
                } else if (output >= 0) {
                    val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                    if (info.size > 0 && !config) muxer.writeSampleData(track, requireNotNull(codec.getOutputBuffer(output)), info)
                    codec.releaseOutputBuffer(output, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
            muxer.stop()
        } finally { muxer.release() }
        check(target.length() in 1..MEDIA_LIMIT && target.renameTo(source))
    } finally {
        codec.release()
        frame.recycle()
        target.delete()
    }
}

private fun fill(image: Image, pixels: IntArray, width: Int, height: Int) {
    val (y, u, v) = image.planes
    for (row in 0 until height) for (column in 0 until width) {
        val color = pixels[row * width + column]
        val r = color shr 16 and 255
        val g = color shr 8 and 255
        val b = color and 255
        y.buffer.put(row * y.rowStride + column * y.pixelStride, ((66 * r + 129 * g + 25 * b + 128 shr 8) + 16).toByte())
        if (row and 1 == 0 && column and 1 == 0) {
            val place = row / 2
            u.buffer.put(place * u.rowStride + column / 2 * u.pixelStride, ((-38 * r - 74 * g + 112 * b + 128 shr 8) + 128).toByte())
            v.buffer.put(place * v.rowStride + column / 2 * v.pixelStride, ((112 * r - 94 * g - 18 * b + 128 shr 8) + 128).toByte())
        }
    }
}
