package space.kscience.controls.ports

import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import space.kscience.controls.api.LifecycleState
import space.kscience.dataforge.context.Context
import space.kscience.dataforge.context.Global
import space.kscience.dataforge.meta.Meta
import kotlin.test.Test
import kotlin.test.assertEquals

// LLM generated code: tests for AsynchronousPort delimiter extensions and chunk handling.
class PortDelimiterTest {

    private class TestAsynchronousPort(context: Context) : AbstractAsynchronousPort(context, Meta.EMPTY) {
        override var lifecycleState: LifecycleState = LifecycleState.STOPPED
            private set

        override suspend fun onOpen() {
            lifecycleState = LifecycleState.STARTED
        }

        override suspend fun stop() {
            super.stop()
            lifecycleState = LifecycleState.STOPPED
        }

        override suspend fun write(data: ByteArray) {
            receive(data)
        }

        suspend fun feed(data: ByteArray) {
            receive(data)
        }

        suspend fun feed(text: String) {
            receive(text.encodeToByteArray())
        }
    }

    /**
     * Test delimitedIncoming with chunks fragmented across multiple incoming packets.
     */
    @Test
    fun testDelimitedIncomingWithFragmentedChunks() = runTest {
        val port = TestAsynchronousPort(Global)
        port.start()

        val delimiter = "\r\n".encodeToByteArray()
        val received = mutableListOf<ByteArray>()

        val job = launch {
            port.delimitedIncoming(delimiter).take(2).toList(received)
        }

        port.feed("part1_")
        port.feed("part2\r\n")
        port.feed("second_phrase\r\n")

        job.join()
        port.stop()

        assertEquals(2, received.size)
        assertEquals("part1_part2\r\n", received[0].decodeToString())
        assertEquals("second_phrase\r\n", received[1].decodeToString())
    }

    /**
     * Test stringsDelimitedIncoming with multiple delimited phrases within a single chunk.
     */
    @Test
    fun testStringsDelimitedIncomingWithMultiplePhrasesInSingleChunk() = runTest {
        val port = TestAsynchronousPort(Global)
        port.start()

        val received = mutableListOf<String>()
        val job = launch {
            port.stringsDelimitedIncoming(";").take(3).toList(received)
        }

        port.feed("alpha;beta;gamma;")

        job.join()
        port.stop()

        assertEquals(listOf("alpha;", "beta;", "gamma;"), received)
    }

    /**
     * Test stringsDelimitedIncoming when multi-byte delimiter is split across chunk boundaries.
     */
    @Test
    fun testStringsDelimitedIncomingWithSplitDelimiter() = runTest {
        val port = TestAsynchronousPort(Global)
        port.start()

        val received = mutableListOf<String>()
        val job = launch {
            port.stringsDelimitedIncoming("::").take(2).toList(received)
        }

        port.feed("first_part:")
        port.feed(":second_part::")

        job.join()
        port.stop()

        assertEquals(listOf("first_part::", "second_part::"), received)
    }

    /**
     * Test stringsDelimitedIncoming with partial delimiter match followed by mismatch before actual delimiter.
     */
    @Test
    fun testDelimiterWithPartialMatchReset() = runTest {
        val port = TestAsynchronousPort(Global)
        port.start()

        val received = mutableListOf<String>()
        val job = launch {
            port.stringsDelimitedIncoming("?:").take(2).toList(received)
        }

        port.feed("hello?world?:next?phrase?:")

        job.join()
        port.stop()

        assertEquals(listOf("hello?world?:", "next?phrase?:"), received)
    }
}
