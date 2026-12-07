package space.kscience.controls.ports

import kotlinx.coroutines.*
import space.kscience.controls.api.LifecycleState
import space.kscience.dataforge.context.*
import space.kscience.dataforge.meta.*
import java.nio.ByteBuffer
import java.nio.channels.AsynchronousCloseException
import java.nio.channels.ByteChannel
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration.Companion.seconds

/**
 * Copy the contents of this buffer to an array
 */
public fun ByteBuffer.copyToArray(limit: Int = limit()): ByteArray {
    rewind()
    val response = ByteArray(limit)
    get(response)
    rewind()
    return response
}

/**
 * A port based on nio [ByteChannel]
 */
public class ChannelPort(
    context: Context,
    attributes: Meta = Meta.EMPTY,
    coroutineContext: CoroutineContext = context.coroutineContext,
    channelBuilder: suspend () -> ByteChannel,
) : AbstractAsynchronousPort(context, attributes, coroutineContext) {

    /**
     * A handler to await port connection
     */
    private val futureChannel: Deferred<ByteChannel> = scope.async(Dispatchers.IO, start = CoroutineStart.LAZY) {
        channelBuilder()
    }

    private var listenerJob: Job? = null

    override val lifecycleState: LifecycleState
        get() = if(listenerJob?.isActive == true) LifecycleState.STARTED else LifecycleState.STOPPED

    override suspend fun onOpen() {
        listenerJob = scope.launch(Dispatchers.IO) {
            val channel = futureChannel.await()
            val buffer = ByteBuffer.allocate(1024)
            while (isActive && channel.isOpen) {
                try {
                    val num = channel.read(buffer)
                    if (num > 0) {
                        receive(buffer.copyToArray(num))
                    }
                    if (num < 0) cancel("The input channel is exhausted")
                } catch (ex: Exception) {
                    if (ex is CancellationException) {
                        ensureActive()
                    }
                    if (ex is AsynchronousCloseException) {
                        logger.info { "Channel $channel closed" }
                    } else {
                        logger.error(ex) { "Channel read error, retrying in 1 second" }
                        delay(1.seconds)
                    }
                }
            }
        }
    }

    override suspend fun write(data: ByteArray): Unit = withContext(Dispatchers.IO) {
        futureChannel.await().write(ByteBuffer.wrap(data))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    override suspend fun stop() {
        listenerJob?.cancel()
        if (futureChannel.isCompleted) {
            futureChannel.getCompleted().close()
        }
        super.stop()
    }
}


