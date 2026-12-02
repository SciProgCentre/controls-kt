package space.kscience.controls.ports

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Test
import space.kscience.dataforge.context.Global
import space.kscience.dataforge.meta.Meta
import java.net.InetSocketAddress
import java.nio.channels.DatagramChannel
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

// LLM generated code: tests for ChannelPort UDP communication, DatagramChannelPort subscription, and delimiter streaming.
class ChannelPortTest {

    /**
     * Test bidirectional UDP communication between two ChannelPort instances on localhost.
     */
    @Test
    fun testTwoChannelPortsCommunicateOverUdp(): Unit = runBlocking(Dispatchers.IO) {
        val host = "localhost"
        val channel1 = DatagramChannel.open().bind(InetSocketAddress(host, 0))
        val port1 = (channel1.localAddress as InetSocketAddress).port
        channel1.close()

        val channel2 = DatagramChannel.open().bind(InetSocketAddress(host, 0))
        val port2 = (channel2.localAddress as InetSocketAddress).port
        channel2.close()

        val channelPort1 = UdpPort.start(
            Global,
            remoteHost = host,
            remotePort = port2,
            localPort = port1,
            localHost = host
        )
        val channelPort2 = UdpPort.start(
            Global,
            remoteHost = host,
            remotePort = port1,
            localPort = port2,
            localHost = host
        )

        try {
            delay(50.milliseconds)
            val messageFrom1 = "Hello from ChannelPort 1"
            val messageFrom2 = "Hello from ChannelPort 2"

            val receiveJob2 = async {
                channelPort2.subscribe().first()
            }
            val receiveJob1 = async {
                channelPort1.subscribe().first()
            }

            channelPort1.send(messageFrom1)
            channelPort2.send(messageFrom2)

            val receivedAt2 = withTimeout(5.seconds) { receiveJob2.await() }
            val receivedAt1 = withTimeout(5.seconds) { receiveJob1.await() }

            assertEquals(messageFrom1, receivedAt2.decodeToString())
            assertEquals(messageFrom2, receivedAt1.decodeToString())
        } finally {
            channelPort1.stop()
            channelPort2.stop()
        }
    }

    /**
     * Test ChannelPort broadcasting/sending messages to DatagramChannelPort subscribing on localhost.
     */
    @Test
    fun testChannelPortBroadcastsAndDatagramChannelPortSubscribes(): Unit = runBlocking(Dispatchers.IO) {
        val host = "localhost"
        val receiverChannel = DatagramChannel.open().apply {
            configureBlocking(false)
            bind(InetSocketAddress(host, 0))
        }
        val port = (receiverChannel.localAddress as InetSocketAddress).port

        val receiverPort = DatagramChannelPort(Global, Meta.EMPTY, receiverChannel)
        receiverPort.start()

        val senderPort = UdpPort.start(
            Global,
            remoteHost = host,
            remotePort = port
        )

        try {
            delay(50.milliseconds)
            val message = "Broadcast message from ChannelPort"
            val receiveJob = async {
                receiverPort.subscribe().first()
            }

            senderPort.send(message)

            val received = withTimeout(5.seconds) { receiveJob.await() }
            assertEquals(message, received.decodeToString())
        } finally {
            senderPort.stop()
            receiverPort.stop()
            receiverChannel.close()
        }
    }

    /**
     * Test ChannelPort streaming delimited phrases over UDP communication.
     */
    @Test
    fun testChannelPortWithDelimitersOverUdp(): Unit = runBlocking(Dispatchers.IO) {
        val host = "localhost"
        val channel1 = DatagramChannel.open().bind(InetSocketAddress(host, 0))
        val port1 = (channel1.localAddress as InetSocketAddress).port
        channel1.close()

        val channel2 = DatagramChannel.open().bind(InetSocketAddress(host, 0))
        val port2 = (channel2.localAddress as InetSocketAddress).port
        channel2.close()

        val receiverPort = UdpPort.start(
            Global,
            remoteHost = host,
            remotePort = port1,
            localPort = port2,
            localHost = host
        )
        val senderPort = UdpPort.start(
            Global,
            remoteHost = host,
            remotePort = port2,
            localPort = port1,
            localHost = host
        )

        try {
            delay(50.milliseconds)
            val receiveJob = async {
                receiverPort.stringsDelimitedIncoming("\n").take(3).toList()
            }

            senderPort.send("line1\n")
            senderPort.send("line2\nline3\n")

            val received = withTimeout(5.seconds) { receiveJob.await() }
            assertEquals(listOf("line1\n", "line2\n", "line3\n"), received)
        } finally {
            receiverPort.stop()
            senderPort.stop()
        }
    }
}
