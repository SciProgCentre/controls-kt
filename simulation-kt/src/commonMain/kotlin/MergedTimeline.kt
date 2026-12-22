package space.kscience.simulation

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.time.Instant

internal class TaggedEvent<E>(
    val event: E,
    val time: Instant,
    val sourceIndex: Int,
    val sourceSequence: Long,
) : Comparable<TaggedEvent<E>> {
    override fun compareTo(other: TaggedEvent<E>): Int {
        val byTime = time.compareTo(other.time)
        if (byTime != 0) return byTime
        val bySource = sourceIndex.compareTo(other.sourceIndex)
        if (bySource != 0) return bySource
        return sourceSequence.compareTo(other.sourceSequence)
    }
}

public class MergedTimeline<E : Any>(
    private val timelines: List<Timeline<E>>,
    private val timeOf: E.() -> Instant,
    coroutineContext: CoroutineContext = EmptyCoroutineContext
) : Timeline<E>, AutoCloseable {

    private val timelineScope: CoroutineScope = CoroutineScope(
        coroutineContext +
                SupervisorJob(coroutineContext[Job]) +
                CoroutineExceptionHandler { _, throwable -> throwable.printStackTrace() } +
                CoroutineName("MergedTimeline")
    )

    override fun timeOf(event: E): Instant = event.timeOf()

    private val initialTime: Instant = timelines.maxOfOrNull { it.time.value } ?: Instant.DISTANT_PAST

    private val _time = MutableStateFlow(initialTime)

    override val time: StateFlow<Instant> get() = _time

    private val observers = MutableStateFlow<Set<TimelineObserver>>(emptySet())

    override suspend fun advance(toTime: Instant) {
        coroutineScope {
            observers.value.forEach { observer ->
                launch {
                    observer.collect(toTime)
                }
            }
        }
    }

    override suspend fun observe(collector: suspend Flow<E>.() -> Unit): TimelineObserver {
        val context = currentCoroutineContext()
        val sourceChannels = List(timelines.size) { Channel<TaggedEvent<E>>(Channel.UNLIMITED) }
        val timelineObservers = timelines.mapIndexed { index, timeline ->
            var sequence = 0L
            timeline.observeEach { event ->
                sourceChannels[index].trySend(TaggedEvent(event, timeOf(event), index, sequence++))
            }
        }

        val observer = object : TimelineObserver {
            private val mutex = Mutex()

            override val time = MutableStateFlow(this@MergedTimeline.time.value)

            private val delivery = ObserverDelivery(
                scope = timelineScope,
                collectorContext = context,
                observerTime = time,
                onTimeAdvanced = { instant ->
                    _time.update { current -> if (instant > current) instant else current }
                },
                collector = collector,
            )

            override suspend fun collect(upTo: Instant) = mutex.withLock {
                require(upTo >= time.value) { "Requested time $upTo is lower than observed ${time.value}" }
                if (delivery.isClosed) return@withLock

                coroutineScope {
                    timelineObservers.forEach { childObserver ->
                        launch {
                            if (upTo >= childObserver.time.value) {
                                childObserver.collect(upTo)
                            }
                        }
                    }
                }

                val batch = ArrayList<TaggedEvent<E>>()
                for (sourceChannel in sourceChannels) {
                    while (true) {
                        val item = sourceChannel.tryReceive().getOrNull() ?: break
                        batch.add(item)
                    }
                }
                batch.sort()
                for (tagged in batch) {
                    if (!delivery.sendAndAwait(tagged.event, tagged.time)) break
                }
            }

            override fun close() {
                if (!delivery.close()) return
                timelineObservers.forEach { it.close() }
                sourceChannels.forEach { it.close() }
                observers.update { it - this }
            }
        }

        observers.update { it + observer }
        return observer
    }

    override fun close() {
        observers.getAndUpdate { emptySet() }.forEach { it.close() }
        timelineScope.cancel()
    }
}
