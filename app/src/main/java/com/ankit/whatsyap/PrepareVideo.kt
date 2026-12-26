@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.ankit.whatsyap

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.effect.FrameDropEffect
import androidx.media3.effect.Presentation
import androidx.media3.transformer.*
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private val encoder = Mutex()

// Keep compatible MP4 files untouched. As in V1, convert other videos to H.264/AAC.
internal suspend fun prepareVideo(context: Context, source: File, mime: String) {
    val extractor = MediaExtractor()
    val effects = mutableListOf<Effect>()
    var convert = mime != "video/mp4"
    try {
        extractor.setDataSource(source.path)
        for (i in 0 until extractor.trackCount) {
            val track = extractor.getTrackFormat(i)
            val codec = track.getString(MediaFormat.KEY_MIME) ?: continue
            if (codec.startsWith("audio/") && codec != MimeTypes.AUDIO_AAC) convert = true
            if (!codec.startsWith("video/")) continue
            if (codec != MimeTypes.VIDEO_H264) convert = true
            if (track.containsKey(MediaFormat.KEY_COLOR_TRANSFER)) {
                val transfer = track.getInteger(MediaFormat.KEY_COLOR_TRANSFER)
                if (transfer == MediaFormat.COLOR_TRANSFER_HLG || transfer == MediaFormat.COLOR_TRANSFER_ST2084)
                    convert = true
            }
            val width = track.getInteger(MediaFormat.KEY_WIDTH)
            val height = track.getInteger(MediaFormat.KEY_HEIGHT)
            val short = minOf(width, height)
            if (short > 1080) {
                val long = (maxOf(width, height) * 1080.0 / short).toInt() and -2
                val rotate = track.containsKey(MediaFormat.KEY_ROTATION) && track.getInteger(MediaFormat.KEY_ROTATION) % 180 != 0
                val portrait = (height > width) != rotate
                effects += Presentation.createForWidthAndHeight(if (portrait) 1080 else long,
                    if (portrait) long else 1080, Presentation.LAYOUT_SCALE_TO_FIT)
            }
            if (track.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                val rate = runCatching { track.getFloat(MediaFormat.KEY_FRAME_RATE) }
                    .getOrElse { track.getInteger(MediaFormat.KEY_FRAME_RATE).toFloat() }
                if (rate > 30) effects += FrameDropEffect.createDefaultFrameDropEffect(30f)
            }
        }
        require(extractor.trackCount > 0)
    } finally { extractor.release() }
    if (!convert && effects.isEmpty()) return
    export(context, source, EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(source))).setEffects(Effects(emptyList(), effects)).build(), encode = true)
}

/** A GIF has no sound track at all. The picture is copied, not encoded again. */
internal suspend fun muteVideo(context: Context, source: File) =
    export(context, source, EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(source))).setRemoveAudio(true).build())

private suspend fun export(context: Context, source: File, item: EditedMediaItem, encode: Boolean = false) {
    encoder.withLock {
        val dest = File(source.path + ".mp4")
        try {
            withContext(Dispatchers.Main.immediate) {
                val finished = CompletableDeferred<Unit>()
                val transformer = Transformer.Builder(context)
                    .apply { if (encode) setVideoMimeType(MimeTypes.VIDEO_H264).setAudioMimeType(MimeTypes.AUDIO_AAC) }
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                            finished.complete(Unit)
                        }
                        override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                            finished.completeExceptionally(exportException)
                        }
                    }).build()
                val composition = Composition.Builder(listOf(EditedMediaItemSequence.Builder(item).build()))
                    .setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL).build()
                try {
                    transformer.start(composition, dest.path)
                    while (!finished.isCompleted) {
                        delay(250)
                        require(dest.length() <= MEDIA_LIMIT)
                    }
                    finished.await()
                } finally { if (!finished.isCompleted) transformer.cancel() }
            }
            require(dest.length() in 1..MEDIA_LIMIT)
            check(dest.renameTo(source))
        } finally { dest.delete() }
    }
}
