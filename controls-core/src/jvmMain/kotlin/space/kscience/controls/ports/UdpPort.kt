package space.kscience.controls.ports

import space.kscience.dataforge.context.Context
import space.kscience.dataforge.context.Factory
import space.kscience.dataforge.context.info
import space.kscience.dataforge.context.logger
import space.kscience.dataforge.meta.Meta
import space.kscience.dataforge.meta.int
import space.kscience.dataforge.meta.number
import space.kscience.dataforge.meta.put
import space.kscience.dataforge.meta.string
import java.net.InetSocketAddress
import java.nio.channels.DatagramChannel
import kotlin.coroutines.CoroutineContext

/**
 * A [space.kscience.dataforge.context.Factory] for UDP connections
 */
public object UdpPort : Factory<AsynchronousPort> {

    public fun build(
        context: Context,
        remoteHost: String,
        remotePort: Int,
        localPort: Int? = null,
        localHost: String? = null,
        coroutineContext: CoroutineContext = context.coroutineContext,
    ): ChannelPort {
        val meta = Meta {
            "name" put "udp://$remoteHost:$remotePort"
            "type" put "udp"
            "remoteHost" put remoteHost
            "remotePort" put remotePort
            localHost?.let { "localHost" put it }
            localPort?.let { "localPort" put it }
        }
        return ChannelPort(context, meta, coroutineContext) {
            DatagramChannel.open().apply {
                //bind the channel to a local port to receive messages
                localPort?.let { bind(InetSocketAddress(localHost ?: "localhost", it)) }
                //connect to remote port to send messages
                connect(InetSocketAddress(remoteHost, remotePort))
                context.logger.info { "Connected to UDP $remotePort on $remoteHost" }
            }
        }
    }

    /**
     * Connect a datagram channel to a remote host/port. If [localPort] is provided, it is used to bind local port for receiving messages.
     */
    public suspend fun start(
        context: Context,
        remoteHost: String,
        remotePort: Int,
        localPort: Int? = null,
        localHost: String = "localhost",
    ): ChannelPort = build(context, remoteHost, remotePort, localPort, localHost).apply { start() }


    override fun build(context: Context, meta: Meta): ChannelPort {
        val remoteHost by meta.string { error("Remote host is not specified") }
        val remotePort by meta.number { error("Remote port is not specified") }
        val localHost: String? by meta.string()
        val localPort: Int? by meta.int()
        return build(context, remoteHost, remotePort.toInt(), localPort, localHost)
    }
}