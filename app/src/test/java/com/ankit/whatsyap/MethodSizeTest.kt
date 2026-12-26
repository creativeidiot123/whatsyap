package com.ankit.whatsyap

import java.io.DataInputStream
import org.junit.Assert.assertTrue
import org.junit.Test

// Android never compiles a method above 16383 instructions, and a release build skips it above 10000.
// Such a method runs interpreted, which made every frame of an open chat slow. An Android instruction
// takes about 1.5 bytes of the class file read here.
class MethodSizeTest {
    @Test fun theBiggestScreensStaySmallEnoughToCompile() {
        for (screen in listOf("Conversation", "Inbox")) {
            val size = codeSize("com/ankit/whatsyap/${screen}Kt.class", screen)
            assertTrue("$screen has $size bytes of code. Move a part of it into its own composable.", size in 1..14_500)
        }
    }

    private fun codeSize(path: String, method: String): Int =
        DataInputStream(checkNotNull(javaClass.classLoader?.getResourceAsStream(path)).buffered()).use { input ->
            input.skipBytes(8)
            val names = HashMap<Int, String>()
            val constants = input.readUnsignedShort()
            var index = 1
            while (index < constants) {
                when (input.readUnsignedByte()) {
                    1 -> names[index] = input.readUTF()
                    7, 8, 16, 19, 20 -> input.skipBytes(2)
                    15 -> input.skipBytes(3)
                    5, 6 -> { input.skipBytes(8); index++ }
                    else -> input.skipBytes(4)
                }
                index++
            }
            input.skipBytes(6)
            repeat(input.readUnsignedShort()) { input.skipBytes(2) }
            var largest = 0
            for (methods in listOf(false, true)) repeat(input.readUnsignedShort()) {
                input.skipBytes(2)
                val name = names[input.readUnsignedShort()]
                input.skipBytes(2)
                repeat(input.readUnsignedShort()) {
                    val attribute = names[input.readUnsignedShort()]
                    val body = ByteArray(input.readInt()).also(input::readFully)
                    if (methods && name == method && attribute == "Code")
                        largest = maxOf(largest, java.nio.ByteBuffer.wrap(body, 4, 4).int)
                }
            }
            largest
        }
}
