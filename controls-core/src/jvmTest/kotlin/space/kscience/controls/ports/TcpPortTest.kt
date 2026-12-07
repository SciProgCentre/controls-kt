package space.kscience.controls.ports

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Test
import space.kscience.controls.api.LifecycleState
import space.kscience.dataforge.context.Global
import space.kscience.dataforge.meta.Meta
import space.kscience.dataforge.meta.get
import space.kscience.dataforge.meta.int
import space.kscience.dataforge.meta.put
import space.kscience.dataforge.meta.string
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

// LLM generated code: tests for TcpPort construction, TCP communication, and connection lifecycle.
class TcpPortTest {

    /** Verifies that an explicitly configured TCP endpoint is reflected in the port metadata. */
    @Test
    fun buildStoresExplicitEndpoint() {
        val port = TcpPort.build(Global, "127.0.0.1", 12345)

        assertEquals("tcp", port.attributes["type"].string)
        assertEquals("127.0.0.1", port.attributes["host"].string)
        assertEquals(12345, port.attributes["port"].int)
        assertEquals("tcp://127.0.0.1:12345", port.attributes["name"].string)
    }

    /** Verifies metadata construction defaults the host and rejects a missing port. */
    @Test
    fun buildFromMetaDefaultsHostAndRequiresPort() {
        val port = TcpPort.build(Global, Meta { "port" put 12345 })

        assertEquals("localhost", port.attributes["host"].string)
        assertEquals(12345, port.attributes["port"].int)
        assertFailsWith<IllegalStateException> { TcpPort.build(Global, Meta.EMPTY) }
    }

    /** Verifies the start convenience method connects, exchanges bytes, and closes its socket. */
    @Test
    fun startConnectsAndTransfersBytes() = verifyTcpCommunication { server ->
        TcpPort.start(Global, server.inetAddress.hostAddress, server.localPort)
    }

    /** Verifies a metadata-built port connects using its default localhost host. */
    @Test
    fun buildFromMetaConnectsAndTransfersBytes() = verifyTcpCommunication { server ->
        TcpPort.build(Global, Meta { "port" put server.localPort }).apply { start() }
    }

    /** Verifies a remote socket close ends the port listener. */
    @Test
    fun remoteCloseStopsPortListener() = runBlocking(Dispatchers.IO) {
        val server = createServer()
        var port: ChannelPort? = null
        var peer: Socket? = null
        val acceptJob = async(Dispatchers.IO) { server.accept() }

        try {
            val tcpPort = TcpPort.build(Global, server.inetAddress.hostAddress, server.localPort).apply { start() }
            port = tcpPort
            val socket = withTimeout(TEST_TIMEOUT) { acceptJob.await() }
            peer = socket
            socket.close()

            withTimeout(TEST_TIMEOUT) {
                while (tcpPort.lifecycleState != LifecycleState.STOPPED) {
                    delay(10.milliseconds)
                }
            }
            assertEquals(LifecycleState.STOPPED, tcpPort.lifecycleState)
        } finally {
            acceptJob.cancel()
            port?.stop()
            peer?.close()
            server.close()
        }
    }
}

private fun verifyTcpCommunication(createPort: suspend (ServerSocket) -> ChannelPort) = runBlocking(Dispatchers.IO) {
    val server = createServer()
    var port: ChannelPort? = null
    var peer: Socket? = null
    val acceptJob = async(Dispatchers.IO) { server.accept() }

    try {
        val tcpPort = createPort(server)
        port = tcpPort
        val socket = withTimeout(TEST_TIMEOUT) { acceptJob.await() }.apply {
            soTimeout = SOCKET_TIMEOUT_MILLIS
        }
        peer = socket

        assertEquals(LifecycleState.STARTED, tcpPort.lifecycleState)

        val bytesToServer = byteArrayOf(1, 2, 3, 4, 5)
        tcpPort.send(bytesToServer)
        assertContentEquals(bytesToServer, readSocketBytes(socket, bytesToServer.size))

        val bytesToPort = byteArrayOf(6, 7, 8, 9)
        val received = async { readPortBytes(tcpPort, bytesToPort.size) }
        socket.getOutputStream().write(bytesToPort)
        socket.getOutputStream().flush()
        assertContentEquals(bytesToPort, withTimeout(TEST_TIMEOUT) { received.await() })

        tcpPort.stop()
        assertEquals(LifecycleState.STOPPED, tcpPort.lifecycleState)
        assertEquals(-1, socket.getInputStream().read())
    } finally {
        acceptJob.cancel()
        port?.stop()
        peer?.close()
        server.close()
    }
}

private suspend fun readPortBytes(port: AsynchronousPort, expectedSize: Int): ByteArray {
    val received = ByteArrayOutputStream(expectedSize)
    port.subscribe().takeWhile { chunk ->
        val remaining = expectedSize - received.size()
        received.write(chunk, 0, minOf(chunk.size, remaining))
        received.size() < expectedSize
    }.collect()
    return received.toByteArray()
}

private fun readSocketBytes(socket: Socket, size: Int): ByteArray = ByteArray(size).also {
    DataInputStream(socket.getInputStream()).readFully(it)
}

private fun createServer(): ServerSocket = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).apply {
    soTimeout = SOCKET_TIMEOUT_MILLIS
}

private const val SOCKET_TIMEOUT_MILLIS = 5_000
private val TEST_TIMEOUT = 5.seconds