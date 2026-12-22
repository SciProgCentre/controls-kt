package space.kscience.simulation

import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.time.Instant

public interface CollectingTimeline<E : Any> : Timeline<E>, TimelineCollector<E>

/**
 * A manually mutable [Timeline] backed by the producer cursor log.
 *
 * @param bufferSize the maximum number of unread buffered events. When full (or `0` for rendezvous), [emit] suspends
 * until observers consume earlier events.
 */
public class SharedTimeline<E : Any>(
    startTime: Instant,
    timeOf: E.() -> Instant,
    bufferSize: Int = Channel.UNLIMITED,
    coroutineContext: CoroutineContext = EmptyCoroutineContext,
) : ProducerTimeline<E>(startTime, timeOf, coroutineContext, bufferSize), CollectingTimeline<E> {

    init {
        require(bufferSize == Channel.UNLIMITED || bufferSize >= 0) {
            "Buffer size must be non-negative or Channel.UNLIMITED, got $bufferSize"
        }
    }

    override val lastEvent: E? get() = log.lastEvent

    override fun events(): Flow<E> = emptyFlow()

    override fun startPump(): Job? = null

    /**
     * Emit new event to the timeline.
     */
    override suspend fun emit(value: E) {
        publishChecked(value, enforceMonotonic = true)
    }

    /**
     * Seal that no further events with timestamps up to [upTo] will be emitted.
     */
    public suspend fun completeThrough(upTo: Instant) {
        log.completeThrough(upTo)
    }

    /**
     * Seal that no further events will be emitted to this timeline.
     */
    public suspend fun finish() {
        log.finish()
    }
}
