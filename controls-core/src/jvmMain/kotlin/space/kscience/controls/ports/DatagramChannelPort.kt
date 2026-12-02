package space.kscience.controls.ports

import kotlinx.coroutines.*
import space.kscience.controls.api.LifecycleState
import space.kscience.dataforge.context.Context
import space.kscience.dataforge.meta.Meta
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.DatagramChannel
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration.Companion.milliseconds

/**
 * A port based on [DatagramSocket] for cases, where [ChannelPort] does not work for some reason
 */
public class DatagramChannelPort(
    override val context: Context,
    attributes: Meta,
    private val channel: DatagramChannel,
    coroutineContext: CoroutineContext = context.coroutineContext,
) : AbstractAsynchronousPort(context, attributes, coroutineContext) {

    private var listenerJob: Job? = null

    override suspend fun onOpen() {
        listenerJob = context.launch(Dispatchers.IO) {
            val buffer: ByteBuffer = ByteBuffer.allocate(1024)

            while (isActive) {
                buffer.clear()
                val sender = channel.receive(buffer)

                if (sender == null) {
                    // No packet available right now — do other work, sleep, etc.
                    delay(50.milliseconds) // avoid a busy-spin loop
                    continue
                }

                buffer.flip()

                val array = ByteArray(buffer.remaining())
                buffer.get(array)

                receive(array)
            }
        }
    }

    override suspend fun stop() {
        listenerJob?.cancel()
        super.stop()
    }

    override val lifecycleState: LifecycleState
        get() = if(listenerJob?.isActive == true) LifecycleState.STARTED else LifecycleState.STOPPED

    override suspend fun write(data: ByteArray): Unit = withContext(Dispatchers.IO) {
        channel.write(ByteBuffer.wrap(data))
    }

}