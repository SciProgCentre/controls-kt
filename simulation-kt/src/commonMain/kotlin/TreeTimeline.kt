package space.kscience.simulation

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.CoroutineContext
import kotlin.time.Instant

/**
 * A timeline that could be forked. The events from the fork appear in parent timeline events, but not vise versa.
 */
public interface ForkingTimeline<E : Any> : CollectingTimeline<E> {
    public suspend fun fork(): ForkingTimeline<E>
}

public class TreeTimeline<E : Any>(
    private val startTime: Instant,
    private val timeOf: E.() -> Instant,
    coroutineContext: CoroutineContext,
) : ForkingTimeline<E>, AutoCloseable {

    private class BranchTracker<E : Any>(
        val startTime: Instant,
        val observer: TimelineObserver,
        val channel: Channel<TaggedEvent<E>>,
    ) {
        fun close() {
            observer.close()
            channel.close()
        }
    }

    private inner class TreeObserver(
        context: CoroutineContext,
        private val localTracker: BranchTracker<E>,
        collector: suspend Flow<E>.() -> Unit,
    ) : TimelineObserver {
        override val time = MutableStateFlow(startTime)

        private val collectMutex = Mutex()
        private val trackersMutex = Mutex()
        private val childTrackers = MutableStateFlow<List<BranchTracker<E>>>(emptyList())

        private val delivery = ObserverDelivery(
            scope = timelineScope,
            collectorContext = context,
            observerTime = time,
            onTimeAdvanced = { instant ->
                _time.update { current -> if (instant > current) instant else current }
            },
            collector = collector,
        )

        suspend fun syncChildren(snapshot: List<TreeTimeline<E>>): List<BranchTracker<E>> = trackersMutex.withLock {
            val existing = childTrackers.value
            if (delivery.isClosed || snapshot.size <= existing.size) return@withLock existing
            val added = mutableListOf<BranchTracker<E>>()
            for (i in existing.size until snapshot.size) {
                val child = snapshot[i]
                val sourceIndex = i + 1
                val branchChannel = Channel<TaggedEvent<E>>(Channel.UNLIMITED)
                var seq = 0L
                val childObserver = child.observeEach { event ->
                    branchChannel.trySend(TaggedEvent(event, timeOf(event), sourceIndex, seq++))
                }
                added.add(BranchTracker(child.startTime, childObserver, branchChannel))
            }
            if (delivery.isClosed) {
                added.forEach { it.close() }
                return@withLock existing
            }
            val updated = existing + added
            childTrackers.value = updated
            updated
        }

        override suspend fun collect(upTo: Instant) = collectMutex.withLock {
            require(upTo >= time.value) { "Requested time $upTo is lower than observed ${time.value}" }
            if (delivery.isClosed) return@withLock

            val trackers = buildList {
                add(localTracker)
                addAll(syncChildren(children.value))
            }

            coroutineScope {
                trackers.forEach { tracker ->
                    if (upTo >= tracker.startTime && upTo >= tracker.observer.time.value) {
                        launch { tracker.observer.collect(upTo) }
                    }
                }
            }

            val batch = ArrayList<TaggedEvent<E>>()
            for (tracker in trackers) {
                while (true) {
                    val item = tracker.channel.tryReceive().getOrNull() ?: break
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
            localTracker.close()
            childTrackers.value.forEach { it.close() }
            observers.update { it - this }
        }
    }

    private val timelineScope: CoroutineScope = CoroutineScope(
        coroutineContext +
                SupervisorJob(coroutineContext[Job]) +
                CoroutineExceptionHandler { _, throwable -> throwable.printStackTrace() } +
                CoroutineName("TreeTimeline[${hashCode().toString(16)}]")
    )

    private val closed = MutableStateFlow(false)

    private val local = SharedTimeline(startTime, timeOf, coroutineContext = timelineScope.coroutineContext)

    private val children = MutableStateFlow<List<TreeTimeline<E>>>(emptyList())

    override fun timeOf(event: E): Instant = event.timeOf()

    private val _time = MutableStateFlow(startTime)

    override val time: StateFlow<Instant> get() = _time

    override val lastEvent: E? get() = local.lastEvent

    override suspend fun emit(value: E) {
        local.emit(value)
    }

    public suspend fun completeThrough(upTo: Instant) {
        local.completeThrough(upTo)
        children.value.forEach { it.completeThrough(upTo) }
    }

    public suspend fun finish() {
        local.finish()
        children.value.forEach { it.finish() }
    }

    private val observers = MutableStateFlow<Set<TreeObserver>>(emptySet())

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
        val localChannel = Channel<TaggedEvent<E>>(Channel.UNLIMITED)
        var localSeq = 0L
        val localObserver = local.observeEach { event ->
            localChannel.trySend(TaggedEvent(event, timeOf(event), 0, localSeq++))
        }
        val observer = TreeObserver(context, BranchTracker(startTime, localObserver, localChannel), collector)
        observer.syncChildren(children.value)
        observers.update { it + observer }
        return observer
    }

    override suspend fun fork(): TreeTimeline<E> {
        check(!closed.value) { "Cannot fork a closed TreeTimeline" }
        val theFork = TreeTimeline(time.value, timeOf, timelineScope.coroutineContext)
        val snapshot = children.updateAndGet { it + theFork }
        if (closed.value) {
            children.update { it - theFork }
            theFork.close()
            throw IllegalStateException("TreeTimeline was closed concurrently")
        }
        observers.value.forEach { it.syncChildren(snapshot) }
        return theFork
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        observers.getAndUpdate { emptySet() }.forEach { it.close() }
        children.value.forEach { it.close() }
        local.close()
        timelineScope.cancel()
    }
}
