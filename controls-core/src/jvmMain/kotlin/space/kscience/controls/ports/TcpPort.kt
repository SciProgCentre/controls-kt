package space.kscience.controls.ports

import space.kscience.dataforge.context.Context
import space.kscience.dataforge.context.Factory
import space.kscience.dataforge.meta.Meta
import space.kscience.dataforge.meta.get
import space.kscience.dataforge.meta.int
import space.kscience.dataforge.meta.put
import space.kscience.dataforge.meta.string
import java.net.InetSocketAddress
import java.nio.channels.SocketChannel
import kotlin.coroutines.CoroutineContext

/**
 * A [space.kscience.dataforge.context.Factory] for TCP connections
 */
public object TcpPort : Factory<AsynchronousPort> {

    public fun build(
        context: Context,
        host: String,
        port: Int,
        coroutineContext: CoroutineContext = context.coroutineContext,
    ): ChannelPort {
        val meta = Meta {
            "name" put "tcp://$host:$port"
            "type" put "tcp"
            "host" put host
            "port" put port
        }
        return ChannelPort(context, meta, coroutineContext) {
            SocketChannel.open(InetSocketAddress(host, port))
        }
    }

    /**
     * Create and open TCP port
     */
    public suspend fun start(
        context: Context,
        host: String,
        port: Int,
        coroutineContext: CoroutineContext = context.coroutineContext,
    ): ChannelPort = build(context, host, port, coroutineContext).apply { start() }

    override fun build(context: Context, meta: Meta): ChannelPort {
        val host = meta["host"].string ?: "localhost"
        val port = meta["port"].int ?: error("Port value for TCP port is not defined in $meta")
        return build(context, host, port)
    }

}