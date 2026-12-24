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
        val file = File.createTempFile("test", ".part", app.cacheDir)
        val player = MediaPlayer()
        try {
            val stop = CompletableDeferred<Unit>()
            val (_, spec) = recordVoice(app, file, stop) { launch { delay(1600); stop.complete(Unit) } }
            assertTrue(spec.seconds >= 1)
            assertTrue(spec.size > 0)
            if (spec.kind == MediaKind.Voice) {
                val magic = ByteArray(4)
                file.inputStream().use { it.read(magic) }
                assertEquals("OggS", magic.decodeToString())
            }
            player.setDataSource(file.path)
            player.prepare()
            assertTrue(player.duration > 0)
        } finally {
            player.release()
            file.delete()
        }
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
}
