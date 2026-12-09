package app.katty.terminal.platform.macos

import kotlin.test.Test
import kotlin.test.assertEquals

// The command lines of macOS (`KERN_PROCARGS2`), read from buffers made by hand: on any system.
class ProcessArgumentsTest {
    @Test
    fun readsTheArgumentsOfABuffer() {
        val buffer = byteArrayOf(2, 0, 0, 0) + "/bin/echo\u0000\u0000\u0000".encodeToByteArray() + "echo\u0000hi there\u0000HOME=/x\u0000".encodeToByteArray()

        assertEquals(listOf("echo", "hi there"), parseProcessArguments(buffer))
    }

    @Test
    fun readsNothingOfTheEnvironmentThatFollowsTheArguments() {
        val arguments = "echo\u0000hi there\u0000"
        val head = byteArrayOf(2, 0, 0, 0) + "/bin/echo\u0000\u0000\u0000".encodeToByteArray()
        val buffer = head + arguments.encodeToByteArray() + "API_KEY=secret\u0000HOME=/x\u0000".encodeToByteArray()

        val parsed = parseProcessArguments(java.lang.foreign.MemorySegment.ofArray(buffer), buffer.size.toLong())

        assertEquals(listOf("echo", "hi there"), parsed.arguments)
        // What was read stops at the end of the last argument: the environment, its secrets with it, is not copied.
        assertEquals((head.size + arguments.length).toLong(), parsed.end)
    }
}
