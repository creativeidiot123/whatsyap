package com.ankit.whatsyap

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VoiceFileTest {
    @get:Rule val folder = TemporaryFolder()

    private class Page(val flags: Int, val samples: Long, val number: Int, val parts: List<Int>, val body: ByteArray)

    private val head = "OpusHead".encodeToByteArray() + byteArrayOf(1, 1, 0x38, 1, 0x80.toByte(), 0xbb.toByte(), 0, 0, 0, 0, 0)
    private val tags = "OpusTags".encodeToByteArray() + ByteArray(8)

    /** 20 ms of sound: 0x78 is one full-band frame. */
    private fun sound(size: Int, fill: Int = size) = ByteArray(size) { fill.toByte() }.also { it[0] = 0x78 }

    private fun parts(packet: ByteArray) = List(packet.size / 255) { 255 } + packet.size % 255

    // Written out bit by bit, so that it doesn't share a mistake with the table in the app.
    private fun checksum(page: ByteArray) = page.fold(0) { sum, byte ->
        (0 until 8).fold(sum xor (byte.toInt() shl 24)) { crc, _ -> if (crc < 0) (crc shl 1) xor 0x04c11db7 else crc shl 1 }
    }

    private fun page(parts: List<Int>, body: ByteArray, flags: Int = 0) =
        ByteBuffer.allocate(27 + parts.size + body.size).order(ByteOrder.LITTLE_ENDIAN).put("OggS".encodeToByteArray())
            .put(0).put(flags.toByte()).putLong(0).putInt(7).putInt(0).putInt(0).put(parts.size.toByte())
            .put(ByteArray(parts.size) { parts[it].toByte() }).put(body).array()

    /** The way Android's recorder writes it: a page for each packet and no last page. */
    private fun recorded(packets: List<ByteArray>): File = folder.newFile().apply {
        writeBytes((listOf(head, tags) + packets).map { page(parts(it), it) }.reduce(ByteArray::plus))
    }

    private fun pages(file: File): List<Page> {
        val raw = file.readBytes()
        val found = mutableListOf<Page>()
        var at = 0
        while (at < raw.size) {
            assertEquals("OggS", raw.decodeToString(at, at + 4))
            val view = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
            val count = raw[at + 26].toInt() and 0xff
            val parts = List(count) { raw[at + 27 + it].toInt() and 0xff }
            val body = at + 27 + count
            val end = body + parts.sum()
            val blank = raw.copyOfRange(at, end).also { it.fill(0, 22, 26) }
            assertEquals(checksum(blank), view.getInt(at + 22))
            found += Page(raw[at + 5].toInt(), view.getLong(at + 6), view.getInt(at + 18), parts, raw.copyOfRange(body, end))
            at = end
        }
        return found
    }

    private fun packets(pages: List<Page>): List<List<Byte>> {
        val open = ByteArrayOutputStream()
        val found = mutableListOf<List<Byte>>()
        for (page in pages) {
            var at = 0
            for (part in page.parts) {
                open.write(page.body, at, part)
                at += part
                if (part < 255) { found += open.toByteArray().toList(); open.reset() }
            }
            assertEquals("No packet may run on to the next page", 0, open.size())
        }
        return found
    }

    private fun check(file: File, sound: List<ByteArray>): List<Page> {
        repackVoice(file)
        val pages = pages(file)
        assertEquals((listOf(head, tags) + sound).map { it.toList() }, packets(pages))
        assertEquals(pages.indices.toList(), pages.map { it.number })
        assertEquals(listOf(2, 0) + List(pages.size - 3) { 0 } + 4, pages.map { it.flags })
        assertEquals(listOf(0L, 0L), pages.take(2).map { it.samples })
        assertEquals(listOf(file.name), folder.root.list()!!.toList())
        return pages
    }

    @Test fun aRecordingGetsPagesOfOneSecondAndAMarkedEnd() {
        val sound = List(120) { sound(60 + it) }
        val pages = check(recorded(sound), sound)
        assertEquals(listOf(48_000L, 96_000L, 115_200L), pages.drop(2).map { it.samples })
    }

    @Test fun theLastPageIsNeverEmpty() {
        for (count in listOf(1, 49, 50, 51, 100)) {
            val sound = List(count) { sound(40) }
            val file = recorded(sound)
            val pages = check(file, sound)
            assertTrue(pages.last().parts.isNotEmpty())
            assertEquals(count * 960L, pages.last().samples)
            file.delete()
        }
    }

    @Test fun theLengthComesFromEachPacket() {
        // 60 ms, two of 20 ms, three of 20 ms and 2.5 ms.
        val sound = listOf(byteArrayOf(0x18, 1), byteArrayOf(0x79, 1, 1), byteArrayOf(0x7b, 3, 1, 1, 1), byteArrayOf(0x80.toByte(), 1))
        val pages = check(recorded(sound), sound)
        assertEquals(2_880L + 1_920 + 2_880 + 120, pages.last().samples)
    }

    @Test fun packetsOfAnySizeStayWhole() {
        val sound = listOf(1, 254, 255, 256, 510, 1275).map { sound(it) } + List(60) { sound(1275, it) }
        check(recorded(sound), sound)
    }

    @Test fun aFileThatIsAlreadyFineKeepsItsSound() {
        val long = sound(600)
        // One packet runs across two pages, which are allowed to be packed any way the writer likes.
        val file = folder.newFile().apply {
            writeBytes(page(parts(head), head, 2) + page(parts(tags), tags) + page(listOf(255), long.copyOf(255)) +
                page(listOf(255, 90, 30), long.copyOfRange(255, 600) + sound(30), 5))
        }
        check(file, listOf(long, sound(30)))
        val once = file.length()
        check(file, listOf(long, sound(30)))
        assertEquals(once, file.length())
    }

    @Test fun aFileItCannotReadIsLeftAlone() {
        val whole = recorded(listOf(sound(50), sound(60))).run { readBytes().also { delete() } }
        val broken = mapOf(
            "empty" to ByteArray(0),
            "cut short" to whole.copyOf(whole.size - 1),
            "cut in a page head" to whole + "OggS".encodeToByteArray(),
            "not Ogg" to ByteArray(200) { it.toByte() },
            "no sound" to page(parts(head), head) + page(parts(tags), tags),
            "another codec" to page(parts(tags), tags) + page(parts(tags), tags) + page(listOf(30), sound(30)),
            "empty packet" to whole + page(listOf(0), ByteArray(0)),
            "unfinished packet" to whole + page(listOf(255), sound(255)),
        )
        for ((name, bytes) in broken) {
            val file = folder.newFile().apply { writeBytes(bytes) }
            assertThrows(name, Exception::class.java) { repackVoice(file) }
            assertArrayEquals(name, bytes, file.readBytes())
            assertEquals(name, listOf(file.name), folder.root.list()!!.toList())
            file.delete()
        }
    }
}
