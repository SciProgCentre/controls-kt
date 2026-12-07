package space.kscience.controls.serial

import com.fazecast.jSerialComm.SerialPort
import kotlinx.coroutines.*
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Timeout
import java.util.*
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class VirtualComBridgeTest {
    @Test
    fun `builds linux socat command`() {
        val firstPort = "/tmp/antenna-a"
        val secondPort = "/tmp/antenna-b"

        assertEquals(
            listOf("socat", "-d", "-d", "PTY,link=$firstPort,raw,echo=0", "PTY,link=$secondPort,raw,echo=0"),
            buildVirtualComBridgeCommand(firstPort, secondPort),
        )
    }

    @Test
    fun `parses installed com0com pairs and resolves endpoint aliases`() {
        val pairs = parseCom0ComPairs(
            """
                HKEY_LOCAL_MACHINE\SYSTEM\CurrentControlSet\Enum\com0com\port\CNCA0\Device Parameters
                    PortName    REG_SZ    CNCA0
                HKEY_LOCAL_MACHINE\SYSTEM\CurrentControlSet\Enum\com0com\port\CNCB0\Device Parameters
                    PortName    REG_SZ    CNCB0
                HKEY_LOCAL_MACHINE\SYSTEM\CurrentControlSet\Enum\com0com\port\CNCA1\Device Parameters
                    PortName    REG_SZ    COM6
                HKEY_LOCAL_MACHINE\SYSTEM\CurrentControlSet\Enum\com0com\port\CNCB1\Device Parameters
                    PortName    REG_SZ    COM5
                HKEY_LOCAL_MACHINE\SYSTEM\CurrentControlSet\Enum\com0com\port\CNCA2\Device Parameters
                    PortName    REG_SZ    COM20
                HKEY_LOCAL_MACHINE\SYSTEM\CurrentControlSet\Enum\com0com\port\unrelated\Device Parameters
                    PortName    REG_SZ    COM99
            """.trimIndent(),
        )

        assertEquals(2, pairs.size, "Incomplete and unrelated registry entries should be ignored")
        assertEquals("CNCA0" to "CNCB0", resolveCom0ComPair("CNCA0", "CNCB0", pairs, listOf("CNCA0", "CNCB0")))
        assertEquals("COM6" to "COM5", resolveCom0ComPair("COM6", "COM5", pairs, listOf("COM6", "COM5")))
        assertEquals("COM5" to "COM6", resolveCom0ComPair("COM5", "COM6", pairs, listOf("COM6", "COM5")))
    }

    @Test
    fun `rejects invalid or unavailable com0com pairs`() {
        val pairs = parseCom0ComPairs(
            """
                HKEY_LOCAL_MACHINE\SYSTEM\CurrentControlSet\Enum\com0com\port\CNCA0\Device Parameters
                    PortName    REG_SZ    COM10
                HKEY_LOCAL_MACHINE\SYSTEM\CurrentControlSet\Enum\com0com\port\CNCB0\Device Parameters
                    PortName    REG_SZ    COM11
                HKEY_LOCAL_MACHINE\SYSTEM\CurrentControlSet\Enum\com0com\port\CNCA1\Device Parameters
                    PortName    REG_SZ    COM12
                HKEY_LOCAL_MACHINE\SYSTEM\CurrentControlSet\Enum\com0com\port\CNCB1\Device Parameters
                    PortName    REG_SZ    COM13
            """.trimIndent(),
        )

        assertFailsWith<IllegalArgumentException> {
            resolveCom0ComPair("COM10", "COM13", pairs, listOf("COM10", "COM13"))
        }
        assertFailsWith<IllegalArgumentException> {
            resolveCom0ComPair("COM10", "COM10", pairs, listOf("COM10"))
        }
        assertFailsWith<IllegalArgumentException> {
            resolveCom0ComPair("COM10", "COM11", pairs, listOf("COM10"))
        }
        assertFailsWith<IllegalArgumentException> {
            resolveCom0ComPair("COM20", "COM21", pairs, listOf("COM20", "COM21"))
        }
    }

    @Test
    fun `supports standard com0com device names without aliases`() {
        val pairs = parseCom0ComPairs(
            """
                HKEY_LOCAL_MACHINE\SYSTEM\CurrentControlSet\Enum\com0com\port\CNCA0\Device Parameters
                HKEY_LOCAL_MACHINE\SYSTEM\CurrentControlSet\Enum\com0com\port\CNCB0\Device Parameters
            """.trimIndent(),
        )

        assertEquals("CNCA0" to "CNCB0", resolveCom0ComPair("CNCA0", "CNCB0", pairs, listOf("CNCA0", "CNCB0")))
    }

    @Test
    fun `rejects invalid or identical port paths`() {
        assertFailsWith<IllegalArgumentException> {
            buildVirtualComBridgeCommand("relative", "/tmp/antenna-b")
        }
        assertFailsWith<IllegalArgumentException> {
            buildVirtualComBridgeCommand("/tmp/antenna,a", "/tmp/antenna-b")
        }
        assertFailsWith<IllegalArgumentException> {
            buildVirtualComBridgeCommand("/tmp/../antenna-a", "/tmp/antenna-b")
        }
        assertFailsWith<IllegalArgumentException> {
            buildVirtualComBridgeCommand("/tmp/antenna-a", "/tmp/antenna-a")
        }
    }

    @Test
    @Timeout(45)
    fun `forwards binary data both ways and removes port links on cancellation`() = runBlocking {
        assumeTrue(
            System.getProperty("os.name").contains("linux", ignoreCase = true) && socatAvailable(),
            "The PTY integration test requires Linux with socat installed",
        )

        val suffix = UUID.randomUUID().toString().replace("-", "")
        val firstPort = "/tmp/virtual-com-$suffix-a"
        val secondPort = "/tmp/virtual-com-$suffix-b"
        val failure = AtomicReference<Throwable?>()
        val exceptionHandler = CoroutineExceptionHandler { _, exception -> failure.set(exception) }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)
        val bridge = scope.launchVirtualComBridge(firstPort, secondPort)

        try {
            awaitPortLinks(firstPort, secondPort, bridge, failure)
            assertTrue(bridge.isActive, "Bridge process should remain active while both ports are bound")

            val firstReceiver = startShell(readCommand(secondPort))
            val firstSender = startShell(writeCommand(firstPort, "\\000\\177\\200\\377"))
            assertEquals("", finishProcess(firstSender))
            assertEquals("00 7f 80 ff", finishProcess(firstReceiver).trim().lowercase().replace(Regex("\\s+"), " "))

            val secondReceiver = startShell(readCommand(firstPort))
            val secondSender = startShell(writeCommand(secondPort, "\\376\\001\\125\\252"))
            assertEquals("", finishProcess(secondSender))
            assertEquals("fe 01 55 aa", finishProcess(secondReceiver).trim().lowercase().replace(Regex("\\s+"), " "))
        } finally {
            bridge.cancelAndJoin()
            scope.cancel()
        }

        assertEquals(null, failure.get(), "Bridge process should stop without an unexpected failure")
        assertTrue(
            awaitPortLinksRemoved(firstPort, secondPort),
            "PTY links should be removed when the bridge is cancelled"
        )
    }

    // LLM generated code: verify an unexpected Linux socat exit remains observable through the bridge job.
    @Test
    @Timeout(30)
    fun `reports unexpected linux socat exit`() = runBlocking {
        assumeTrue(
            System.getProperty("os.name").contains("linux", ignoreCase = true) && socatAvailable(),
            "The socat failure test requires Linux with socat installed",
        )

        val suffix = UUID.randomUUID().toString().replace("-", "")
        val firstPort = "/tmp/virtual-com-failure-$suffix-a"
        val secondPort = "/tmp/virtual-com-failure-$suffix-missing/b"
        val failure = AtomicReference<Throwable?>()
        val exceptionHandler = CoroutineExceptionHandler { _, exception -> failure.set(exception) }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)
        val bridge = scope.launchVirtualComBridge(firstPort, secondPort)
        val completion = AtomicReference<Throwable?>()
        bridge.invokeOnCompletion { completion.set(it) }

        try {
            withTimeout(TimeUnit.SECONDS.toMillis(10)) { bridge.join() }
        } finally {
            bridge.cancelAndJoin()
            scope.cancel()
        }

        assertTrue(completion.get() is IllegalStateException, "Unexpected socat exit should fail the bridge job")
        assertTrue(failure.get() is IllegalStateException, "Unexpected socat exit should reach the exception handler")
    }

    @Test
    @Timeout(30)
    fun `forwards binary data through an installed native Windows com0com pair`() = runBlocking {
        assumeTrue(
            System.getProperty("os.name").startsWith("Windows", ignoreCase = true),
            "Windows-only integration test"
        )
        val ports = try {
            resolveNativeCom0ComPair("CNCA0", "CNCB0")
        } catch (failure: Exception) {
            assumeTrue(false, "The default com0com pair is unavailable: ${failure.message}")
            return@runBlocking
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val bridge = scope.launchVirtualComBridge(ports.first, ports.second)
        var firstPort: SerialPort? = null
        var secondPort: SerialPort? = null
        try {
            assertTrue(bridge.isActive, "The com0com lease should remain active until cancellation")
            firstPort = openSerialPort(ports.first)
            secondPort = openSerialPort(ports.second)
            assertSerialTransfer(firstPort, secondPort, byteArrayOf(0x00, 0x7f, 0x80.toByte(), 0xff.toByte()))
            assertSerialTransfer(secondPort, firstPort, byteArrayOf(0xfe.toByte(), 0x01, 0x55, 0xaa.toByte()))
        } finally {
            firstPort?.closePort()
            secondPort?.closePort()
            bridge.cancelAndJoin()
            scope.cancel()
        }

        assertTrue(bridge.isCancelled, "Cancelling the lease should not remove persistent com0com ports")
        assertEquals(ports, resolveNativeCom0ComPair("CNCA0", "CNCB0"))
    }

    private suspend fun awaitPortLinks(
        firstPort: String,
        secondPort: String,
        bridge: Job,
        failure: AtomicReference<Throwable?>,
    ) {
        val script = $$"""
            attempt=0
            while [ "$attempt" -lt 200 ]; do
                [ -e '$$firstPort' ] && [ -e '$$secondPort' ] && exit 0
                sleep 0.05
                attempt=$((attempt + 1))
            done
            exit 1
        """.trimIndent()
        val process = startShell(script)
        assertTrue(process.waitFor(12, TimeUnit.SECONDS), "Timed out waiting for PTY links")
        assertEquals(
            0,
            process.exitValue(),
            "PTY links were not created; bridge active=${bridge.isActive}, failure=${failure.get()}",
        )
    }

    private fun awaitPortLinksRemoved(firstPort: String, secondPort: String): Boolean {
        val process = startShell("test ! -e '$firstPort' && test ! -L '$firstPort' && test ! -e '$secondPort' && test ! -L '$secondPort'")
        return process.waitFor(10, TimeUnit.SECONDS) && process.exitValue() == 0
    }

    private fun socatAvailable(): Boolean = try {
        val process = startShell("command -v socat >/dev/null 2>&1")
        process.waitFor(10, TimeUnit.SECONDS) && process.exitValue() == 0
    } catch (_: Exception) {
        false
    }

    private fun openSerialPort(portName: String): SerialPort = SerialPort.getCommPort(portName).apply {
        setComPortParameters(9600, 8, SerialPort.ONE_STOP_BIT, SerialPort.NO_PARITY)
        setComPortTimeouts(SerialPort.TIMEOUT_READ_BLOCKING, 2000, 0)
        check(openPort()) { "Could not open com0com port $portName" }
    }

    private fun assertSerialTransfer(sender: SerialPort, receiver: SerialPort, expected: ByteArray) {
        assertEquals(expected.size, sender.writeBytes(expected, expected.size))
        val received = ByteArray(expected.size)
        assertEquals(expected.size, receiver.readBytes(received, received.size))
        assertTrue(expected.contentEquals(received))
    }

    private fun startShell(script: String): Process {
        return ProcessBuilder("sh", "-c", script).start()
    }

    private fun readCommand(port: String): String = "dd if='$port' bs=1 count=4 2>/dev/null | od -An -tx1"

    private fun writeCommand(port: String, octalBytes: String): String = "printf '$octalBytes' > '$port'"

    private fun finishProcess(process: Process): String {
        assertTrue(process.waitFor(10, TimeUnit.SECONDS), "Timed out waiting for port traffic")
        assertEquals(0, process.exitValue(), process.errorStream.bufferedReader().readText())
        return process.inputStream.bufferedReader().readText()
    }
}