@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.ankit.whatsyap

import androidx.media3.common.util.Util
import androidx.media3.container.OpusUtil
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.random.Random

private const val PAGE_HEAD = 27
private const val PAGE_PARTS = 255
private const val PAGE_SAMPLES = 48_000 // One second. Opus always counts at 48 kHz.
private const val FIRST_PAGE = 2
private const val LAST_PAGE = 4

/**
 * Android's recorder gives every 20 ms its own Ogg page and never marks the last one, which strict players may refuse.
 * Packs the same sound into ordinary pages. When it throws, the recording is still as it was.
 */
internal fun repackVoice(file: File) {
    val part = File.createTempFile("voice-", ".part", file.parentFile)
    try {
        file.inputStream().buffered().use { source ->
            part.outputStream().buffered().use { out -> repack(source, OggPages(out)) }
        }
        check(part.renameTo(file))
    } finally { part.delete() }
}

private fun repack(source: InputStream, pages: OggPages) {
    var count = 0
    readPackets(source) { packet ->
        when (count++) {
            0 -> { require(packet.startsWith("OpusHead")); pages.add(packet, 0); pages.end(FIRST_PAGE) }
            1 -> { require(packet.startsWith("OpusTags")); pages.add(packet, 0); pages.end() }
            else -> pages.add(packet, OpusUtil.parsePacketAudioSampleCount(ByteBuffer.wrap(packet)).also { require(it > 0) })
        }
    }
    require(count > 2)
    pages.end(LAST_PAGE)
}

private fun ByteArray.startsWith(text: String) = size >= text.length && text.indices.all { this[it] == text[it].code.toByte() }

/** A packet is cut into parts of 255 bytes. The first shorter part ends it, maybe on a later page. */
private fun readPackets(source: InputStream, onPacket: (ByteArray) -> Unit) {
    val input = DataInputStream(source)
    val head = ByteArray(PAGE_HEAD)
    val packet = ByteArrayOutputStream()
    while (true) {
        val first = input.read()
        if (first < 0) break
        head[0] = first.toByte()
        input.readFully(head, 1, PAGE_HEAD - 1)
        require(head.startsWith("OggS"))
        val parts = ByteArray(head.last().toInt() and 0xff).also(input::readFully)
        for (part in parts) {
            val size = part.toInt() and 0xff
            packet.write(ByteArray(size).also(input::readFully))
            if (size < PAGE_PARTS) {
                onPacket(packet.toByteArray())
                packet.reset()
            }
        }
    }
    require(packet.size() == 0)
}

/** Only whole packets go on a page. The newest page stays open, so that [end] can mark it as the last. */
private class OggPages(private val out: OutputStream) {
    private val serial = Random.nextInt()
    private val parts = ByteArrayOutputStream(PAGE_PARTS)
    private val body = ByteArrayOutputStream()
    private var number = 0
    private var held = 0
    private var total = 0L

    fun add(packet: ByteArray, samples: Int) {
        val needed = packet.size / PAGE_PARTS + 1
        require(needed <= PAGE_PARTS)
        if (parts.size() + needed > PAGE_PARTS || held + samples > PAGE_SAMPLES && held > 0) end()
        repeat(needed - 1) { parts.write(PAGE_PARTS) }
        parts.write(packet.size % PAGE_PARTS)
        body.write(packet)
        held += samples
        total += samples
    }

    fun end(flags: Int = 0) {
        val page = ByteBuffer.allocate(PAGE_HEAD + parts.size() + body.size()).order(ByteOrder.LITTLE_ENDIAN)
            .put("OggS".encodeToByteArray()).put(0).put(flags.toByte())
            .putLong(total).putInt(serial).putInt(number++).putInt(0)
            .put(parts.size().toByte()).put(parts.toByteArray()).put(body.toByteArray())
        // The checksum covers the whole page, with zeros in its own place.
        page.putInt(22, Util.crc32(page.array(), 0, page.capacity(), 0))
        out.write(page.array())
        parts.reset()
        body.reset()
        held = 0
    }
}
