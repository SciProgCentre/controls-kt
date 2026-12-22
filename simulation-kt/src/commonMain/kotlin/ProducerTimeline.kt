package space.kscience.simulation

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Instant

/**
 * A general abstraction for timelines that could produce new events
 */
public abstract class ProducerTimeline<E : Any>(
    protected var startTime: Instant,
    private val timeOf: E.() -> Instant,
    coroutineContext: CoroutineContext,
    private val bufferSize: Int,
) : Timeline<E>, AutoCloseable {

    public constructor(
        startTime: Instant,
        timeOf: E.() -> Instant,
        coroutineContext: CoroutineContext,
    ) : this(startTime, timeOf, coroutineContext, Channel.UNLIMITED)

    protected val timelineScope: CoroutineScope = CoroutineScope(
        coroutineContext +
                SupervisorJob(coroutineContext[Job]) +
                CoroutineExceptionHandler { _, throwable -> throwable.printStackTrace() } +
                CoroutineName("Timeline[${hashCode().toString(16)}]")
    )

    internal val log: TimelineCursorLog<E> = TimelineCursorLog(startTime)

    override fun timeOf(event: E): Instant = event.timeOf()

    private val observers = MutableStateFlow<Set<TimelineObserver>>(emptySet())

    private val _time = MutableStateFlow(startTime)

    override val time: StateFlow<Instant> get() = _time

    internal val activeDemands: MutableStateFlow<Map<Long, Instant>> = MutableStateFlow(emptyMap())

    private val pumpStarted = MutableStateFlow(false)
    private var pumpJob: Job? = null

    protected fun advanceTimelineTime(instant: Instant) {
        _time.update { current -> if (instant > current) instant else current }
    }

    protected suspend fun publish(event: E) {
        log.append(event, timeOf(event), capacity = bufferSize)
    }

    internal suspend fun publishChecked(event: E, enforceMonotonic: Boolean) {
        log.append(event, timeOf(event), capacity = bufferSize, enforceMonotonic = enforceMonotonic)
    }

    protected open fun startPump(): Job? = timelineScope.launch {
        try {
            events().collect { event ->
                publish(event)
            }
            log.finish()
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            log.fail(t)
        }
    }

    protected fun ensurePumpStarted() {
        if (pumpStarted.compareAndSet(false, true)) {
            pumpJob = startPump()
        }
    }

    override suspend fun advance(toTime: Instant) {
        coroutineScope {
            observers.value.forEach { observer ->
                launch {
                    observer.collect(toTime)
                }
            }
        }
    }

    /**
     * Flow unobserved events starting at [time]. The flow could be interrupted if timeline changes
     */
    protected abstract fun events(): Flow<E>

    override suspend fun observe(collector: suspend Flow<E>.() -> Unit): TimelineObserver {
        val context = currentCoroutineContext()
        val readerId = log.registerReader()
        val observer = object : TimelineObserver {
            override val time = MutableStateFlow(startTime)

            private val mutex = Mutex()
            private val delivery = ObserverDelivery(
                scope = timelineScope,
                collectorContext = context,
                observerTime = time,
                onTimeAdvanced = ::advanceTimelineTime,
                collector = collector,
            )

            override suspend fun collect(upTo: Instant) = mutex.withLock {
                require(upTo >= time.value) { "Requested time $upTo is lower than observed ${time.value}" }
                if (delivery.isClosed) {
                    close()
                    return@withLock
                }
                activeDemands.update { it + (readerId to upTo) }
                try {
                    ensurePumpStarted()
                    while (!delivery.isClosed) {
                        when (val next = log.nextFor(readerId, upTo)) {
                            is TimelineCursorLog.PollResult.Event -> {
                                if (!delivery.sendAndAwait(next.event, next.time)) {
                                    close()
                                    break
                                }
                            }
                            TimelineCursorLog.PollResult.Done -> break
                        }
                    }
                } finally {
                    activeDemands.update { it - readerId }
                }
            }

            override fun close() {
                if (!delivery.close()) return
                observers.update { it - this }
                timelineScope.launch(start = CoroutineStart.UNDISPATCHED) {
                    withContext(NonCancellable) { log.unregisterReader(readerId) }
                }
            }
        }
        observers.update { it + observer }
        return observer
    }

    override fun close() {
        pumpStarted.value = true
        observers.getAndUpdate { emptySet() }.forEach { it.close() }
        pumpJob?.cancel()
        timelineScope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable) { log.finish() }
        }
        timelineScope.cancel()
    }
}
