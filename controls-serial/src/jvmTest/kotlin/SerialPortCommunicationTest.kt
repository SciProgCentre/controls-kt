package space.kscience.controls.serial

import com.fazecast.jSerialComm.SerialPort
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Timeout
import space.kscience.controls.api.LifecycleState
import space.kscience.dataforge.context.Global
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

// LLM generated code: cross-platform virtual-serial integration tests for synchronous and asynchronous ports.
class SerialPortCommunicationTest {

    @Test
    @Timeout(value = 45, unit = TimeUnit.SECONDS)
    fun `asynchronous serial ports exchange binary data in both directions`() = runBlocking(Dispatchers.IO) {
        withVirtualSerialBridge { firstPortName, secondPortName ->
            var firstPort: AsynchronousSerialPort? = null
            var secondPort: AsynchronousSerialPort? = null

            try {
                firstPort = AsynchronousSerialPort.start(Global, firstPortName, coroutineContext = Dispatchers.IO)
                secondPort = AsynchronousSerialPort.start(Global, secondPortName, coroutineContext = Dispatchers.IO)
                assertEquals(LifecycleState.STARTED, firstPort.lifecycleState)
                assertEquals(LifecycleState.STARTED, secondPort.lifecycleState)

                val firstPayload = byteArrayOf(0x00, 0x7f, 0x80.toByte(), 0xff.toByte())
                val secondPayload = byteArrayOf(0xfe.toByte(), 0x01, 0x55, 0xaa.toByte())
                val firstReceived = this@runBlocking.async { firstPort.readExactly(firstPayload.size) }
                val secondReceived = this@runBlocking.async { secondPort.readExactly(secondPayload.size) }

                firstPort.send(firstPayload)
                secondPort.send(secondPayload)

                assertContentEquals(firstPayload, withTimeout(TEST_TIMEOUT) { secondReceived.await() })
                assertContentEquals(secondPayload, withTimeout(TEST_TIMEOUT) { firstReceived.await() })
            } finally {
                firstPort?.stop()
                secondPort?.stop()
            }

            assertEquals(LifecycleState.STOPPED, firstPort.lifecycleState)
            assertEquals(LifecycleState.STOPPED, secondPort.lifecycleState)
        }
    }

    @Test
    @Timeout(value = 45, unit = TimeUnit.SECONDS)
    fun `synchronous serial port exchanges a request and fixed size response`() = runBlocking(Dispatchers.IO) {
        withVirtualSerialBridge { synchronousPortName, asynchronousPortName ->
            var synchronousPort: SynchronousSerialPort? = null
            var asynchronousPort: AsynchronousSerialPort? = null
            var responder: kotlinx.coroutines.Deferred<Unit>? = null

            try {
                synchronousPort = SynchronousSerialPort.start(
                    Global,
                    synchronousPortName,
                    additionalConfig = {
                        setComPortTimeouts(SerialPort.TIMEOUT_READ_BLOCKING, SERIAL_TIMEOUT_MILLIS, 0)
                    },
                )
                asynchronousPort = AsynchronousSerialPort.start(
                    Global,
                    asynchronousPortName,
                    coroutineContext = Dispatchers.IO,
                )
                assertEquals(LifecycleState.STARTED, synchronousPort.lifecycleState)
                assertEquals(LifecycleState.STARTED, asynchronousPort.lifecycleState)

                val request = byteArrayOf(0x12, 0x00, 0x34, 0xff.toByte())
                val response = byteArrayOf(0x65, 0x00, 0x76, 0x87.toByte(), 0x98.toByte(), 0xa9.toByte())
                responder = async {
                    assertContentEquals(request, asynchronousPort.readExactly(request.size))
                    asynchronousPort.send(response.copyOfRange(0, 2))
                    delay(20.milliseconds)
                    asynchronousPort.send(response.copyOfRange(2, response.size))
                }

                val received = withTimeout(TEST_TIMEOUT) {
                    synchronousPort.respondFixedMessageSize(request, response.size)
                }
                assertContentEquals(response, received)
                withTimeout(TEST_TIMEOUT) { responder.await() }
            } finally {
                responder?.cancelAndJoin()
                synchronousPort?.stop()
                asynchronousPort?.stop()
            }

            assertEquals(LifecycleState.STOPPED, synchronousPort.lifecycleState)
            assertEquals(LifecycleState.STOPPED, asynchronousPort.lifecycleState)
        }
    }
}

private suspend fun withVirtualSerialBridge(block: suspend (String, String) -> Unit) {
    val osName = System.getProperty("os.name")
    val isWindows = osName.startsWith("Windows", ignoreCase = true)
    val isLinux = osName.contains("Linux", ignoreCase = true)
    assumeTrue(isWindows || isLinux, "Virtual serial integration tests require Linux or Windows")

    val portNames = if (isWindows) {
        try {
            resolveNativeCom0ComPair("CNCA0", "CNCB0")
        } catch (failure: Exception) {
            assumeTrue(false, "The default com0com pair is unavailable: ${failure.message}")
            throw failure
        }
    } else {
        assumeTrue(socatAvailable(), "The Linux virtual serial integration tests require socat")
        val suffix = UUID.randomUUID().toString().replace("-", "")
        "/tmp/virtual-serial-$suffix-a" to "/tmp/virtual-serial-$suffix-b"
    }

    val failure = AtomicReference<Throwable?>()
    val exceptionHandler = CoroutineExceptionHandler { _, throwable -> failure.compareAndSet(null, throwable) }
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)
    val bridge = scope.launchVirtualComBridge(portNames.first, portNames.second)

    try {
        if (isLinux) awaitLinuxPortLinks(portNames.first, portNames.second, bridge, failure)
        block(portNames.first, portNames.second)
    } finally {
        withContext(NonCancellable) {
            bridge.cancelAndJoin()
            scope.cancel()
        }
    }
}

private suspend fun awaitLinuxPortLinks(
    firstPort: String,
    secondPort: String,
    bridge: kotlinx.coroutines.Job,
    failure: AtomicReference<Throwable?>,
) {
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
    while (System.nanoTime() < deadline) {
        failure.get()?.let { throw AssertionError("Virtual serial bridge failed to start", it) }
        check(bridge.isActive) { "Virtual serial bridge exited before creating PTY links" }
        if (File(firstPort).exists() && File(secondPort).exists()) return
        delay(50.milliseconds)
    }
    throw AssertionError("Timed out waiting for virtual serial PTY links")
}

private fun socatAvailable(): Boolean {
    val process = try {
        ProcessBuilder("sh", "-c", "command -v socat").start()
    } catch (_: Exception) {
        return false
    }

    return try {
        process.waitFor(5, TimeUnit.SECONDS) && process.exitValue() == 0
    } finally {
        if (process.isAlive) process.destroyForcibly()
    }
}

private suspend fun AsynchronousSerialPort.readExactly(size: Int): ByteArray {
    require(size > 0)
    val result = ByteArrayOutputStream(size)
    subscribe().takeWhile { chunk ->
        val remaining = size - result.size()
        if (remaining > 0) result.write(chunk, 0, minOf(chunk.size, remaining))
        result.size() < size
    }.collect()
    return result.toByteArray()
}

private val TEST_TIMEOUT = 8.seconds
private const val SERIAL_TIMEOUT_MILLIS = 5_000