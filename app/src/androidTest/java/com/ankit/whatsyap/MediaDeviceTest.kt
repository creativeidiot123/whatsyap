package com.ankit.whatsyap

import android.Manifest
import android.provider.MediaStore
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class MediaDeviceTest {
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun contentUriPreservesDocumentAndPreparesPhoto() = runBlocking {
        assumeTrue(android.os.Build.VERSION.SDK_INT >= 29)
        val resolver = app.contentResolver
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            android.content.ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "whatsyap-test.png")
                put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }))
        val files = MediaFiles(app, "web-media-test")
        try {
            val image = Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888)
            val bytes = java.io.ByteArrayOutputStream().also { image.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
            image.recycle()
            requireNotNull(resolver.openOutputStream(uri)).use { it.write(bytes) }
            val draft = requireNotNull(prepareProfilePhoto(app.applicationContext as android.app.Application, uri))
            assertEquals(640, draft.preview.width)
            assertEquals(640, draft.preview.height)
            assertTrue(validSetting("photo", "", draft.bytes))
            val (_, document, doc) = files.stageAttachment(uri, MediaKind.Document)
            try {
                assertArrayEquals(bytes, document.readBytes())
                assertEquals("image/png", doc.mime)
            } finally { document.delete() }
            val (_, photo, spec) = files.stageAttachment(uri, MediaKind.Photo)
            try {
                assertEquals("image/jpeg", spec.mime)
                assertEquals(320, spec.width)
                assertEquals(240, spec.height)
                assertTrue(spec.previewBytes().size in 1..8192)
            } finally { photo.delete() }
            Unit
        } finally { resolver.delete(uri, null, null) }
    }

    @Test fun photoDecodingBoundsMemory() {
        val file = File.createTempFile("photo", ".jpg", app.cacheDir)
        try {
            val bitmap = Bitmap.createBitmap(1600, 800, Bitmap.Config.ARGB_8888)
            file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it)) }
            bitmap.recycle()
            val preview = decodePhoto(file, 800)
            assertEquals(800, preview.width)
            assertEquals(400, preview.height)
            preview.recycle()
        } finally { file.delete() }
    }

    // Only on a test device explicitly provisioned with the recording permission.
    @Test fun microphoneProducesPlayableAudio() = runBlocking {
        assumeTrue(app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
        var file: File? = null
        val player = MediaPlayer()
        try {
            val done = CompletableDeferred<MediaSpec>()
            val recorder = withContext(Dispatchers.Main) {
                VoiceRecorder(app, this@runBlocking, {}, { made, spec -> file = made; done.complete(spec) }, { error("recorder") })
                    .also { it.start(held = false) }
            }
            delay(1800)
            recorder.togglePause()
            delay(3000)
            recorder.togglePause()
            delay(1800)
            assertTrue(recorder.send())
            val spec = done.await()
            // About 3.6 seconds were recorded. The pause of 3 more is not part of the clip.
            assertTrue("${spec.seconds}", spec.seconds in 2..4)
            val file = requireNotNull(file)
            assertTrue(spec.seconds >= 1)
            assertTrue(spec.size > 0)
            if (spec.kind == MediaKind.Voice) {
                assertEquals(file.length(), spec.size)
                // Pages of a second instead of one for every 20 ms, and the last one is marked.
                val raw = file.readBytes()
                val pages = (0..raw.size - 27).filter { raw.decodeToString(it, it + 4) == "OggS" }
                assertTrue("${pages.size}", pages.size in 4..8)
                assertEquals(4, raw[pages.last() + 5].toInt())
                // Longer pages must not make jumping within the note miss by more than one of them.
                val extractor = android.media.MediaExtractor()
                try {
                    extractor.setDataSource(file.path)
                    extractor.selectTrack(0)
                    extractor.seekTo(2_000_000, android.media.MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                    assertTrue("${extractor.sampleTime}", extractor.sampleTime in 950_000L..3_050_000L)
                } finally { extractor.release() }
            }
            player.setDataSource(file.path)
            player.prepare()
            assertTrue("${player.duration}", player.duration in 2_500..5_000)
        } finally {
            player.release()
            file?.delete()
        }
    }

    // A recognizer that stops listening leaves the pipe full. That must not hold the app up.
    @Test fun voiceToTextCanBeStoppedWhileNobodyListens() = runBlocking {
        assumeTrue(android.os.Build.VERSION.SDK_INT >= 30)
        val file = File.createTempFile("tone", ".wav", app.cacheDir)
        try {
            val samples = 16_000 * 2 * 20 // Twenty seconds, far more than a pipe holds.
            file.writeBytes(java.nio.ByteBuffer.allocate(44 + samples).order(java.nio.ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".encodeToByteArray()); putInt(36 + samples); put("WAVEfmt ".encodeToByteArray()); putInt(16)
                putShort(1); putShort(1); putInt(16_000); putInt(32_000); putShort(2); putShort(16)
                put("data".encodeToByteArray()); putInt(samples)
            }.array())
            // All of it arrives when somebody reads.
            val (input, output) = android.os.ParcelFileDescriptor.createPipe()
            val feed = launch { VoiceText.feed(file, output) }
            val read = withContext(Dispatchers.IO) { android.os.ParcelFileDescriptor.AutoCloseInputStream(input).use { it.readBytes().size } }
            feed.join()
            assertTrue("$read", read in samples - 6_400..samples)
            val (idle, full) = android.os.ParcelFileDescriptor.createPipe()
            val stuck = launch { VoiceText.feed(file, full) }
            delay(1_500)
            assertTrue(stuck.isActive)
            withTimeout(3_000) { stuck.cancelAndJoin() }
            idle.close()
        } finally { file.delete() }
    }

    // Optional fixture in the test app's cache, e.g. a one-second VP8 WebM test pattern.
    @Test fun videoConversionProducesPlayableMp4() = runBlocking {
        val input = File(app.cacheDir, "test-pattern.webm")
        assumeTrue(input.exists())
        val file = File.createTempFile("video", ".part", app.cacheDir)
        val reader = MediaMetadataRetriever()
        try {
            input.copyTo(file, overwrite = true)
            prepareVideo(app, file, "video/webm")
            reader.setDataSource(file.path)
            assertEquals("video/mp4", reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE))
            assertEquals("yes", reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO))
            val size = file.length()
            prepareVideo(app, file, "video/mp4")
            assertEquals(size, file.length())
        } finally {
            reader.release()
            file.delete()
        }
    }

    // Needs no sample file: three coloured frames become a video, which is then converted and muted.
    @Test fun aGifBecomesAVideoThatCanBeConvertedAndMuted() = runBlocking {
        val file = File.createTempFile("gif", ".part", app.cacheDir)
        fun <T> read(action: (MediaMetadataRetriever) -> T): T {
            val reader = MediaMetadataRetriever()
            return try { reader.setDataSource(file.path); action(reader) } finally { reader.release() }
        }
        try {
            file.writeBytes(android.util.Base64.decode(GIF, android.util.Base64.DEFAULT))
            gifToVideo(file)
            val steps = listOf<suspend () -> Unit>({}, { prepareVideo(app, file, "video/webm") }, { muteVideo(app, file) })
            for ((index, step) in steps.withIndex()) {
                step()
                read {
                    assertEquals("$index", "video/mp4", it.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE))
                    assertEquals("$index", "yes", it.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO))
                    assertNull("$index", it.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO))
                    assertTrue("$index", it.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong() in 300..1500)
                }
            }
        } finally { file.delete() }
    }

    private companion object {
        const val GIF = "R0lGODlhQAAwAIEAAMgoKAAAAAAAAAAAACH/C05FVFNDQVBFMi4wAwEAAAAh+QQAFAAAACwAAAAAQAAwAAAIWgABCBxIsKDBgwgTKlzIsKHDhxAjSpxIsaLFixgzatzIsaPHjyBDihxJsqTJkyhTqlzJsqXLlzBjypxJs6bNmzhz6tzJs6fPn0CDCh1KtKjRo0iTKl3KtGnRgAAh+QQBFAABACwAAAAAQAAwAIEoyCgAAAAAAAAAAAAIWgABCBxIsKDBgwgTKlzIsKHDhxAjSpxIsaLFixgzatzIsaPHjyBDihxJsqTJkyhTqlzJsqXLlzBjypxJs6bNmzhz6tzJs6fPn0CDCh1KtKjRo0iTKl3KtGnRgAAh+QQBFAABACwAAAAAQAAwAIEoKMgAAAAAAAAAAAAIWgABCBxIsKDBgwgTKlzIsKHDhxAjSpxIsaLFixgzatzIsaPHjyBDihxJsqTJkyhTqlzJsqXLlzBjypxJs6bNmzhz6tzJs6fPn0CDCh1KtKjRo0iTKl3KtGnRgAA7"
    }
}
