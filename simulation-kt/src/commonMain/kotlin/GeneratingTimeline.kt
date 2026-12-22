package space.kscience.simulation

import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.*
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.time.Duration
import kotlin.time.Instant

/**
 * Suspend the collection of this [Flow] until event time is not greater than threshold.
 */
public fun <E : WithTime> Flow<E>.withTimeThreshold(
    threshold: Flow<Instant>
): Flow<E> = transform { event ->
    threshold.first { it >= event.time }
    emit(event)
}

/**
 * @param lookaheadInterval an interval for generated events ahead of the last observed event.
 */
public class GeneratingTimeline<E : Any>(
    origin: E,
    private val lookaheadInterval: Duration,
    timeOf: E.() -> Instant,
    coroutineContext: CoroutineContext = EmptyCoroutineContext,
    private val generator: suspend TimelineCollector<E>.(E) -> Unit
) : ProducerTimeline<E>(timeOf(origin), timeOf, coroutineContext) {

    init {
        require(!lookaheadInterval.isNegative()) {
            "Lookahead interval must be non-negative, got $lookaheadInterval"
        }
    }

    private val speculative = SpeculativeGeneration(
        initialOrigin = origin,
        lookaheadInterval = lookaheadInterval,
        timeOf = timeOf,
        scope = timelineScope,
        log = log,
        timelineTime = time,
        activeDemands = activeDemands,
        generator = generator,
    )

    override fun events(): Flow<E> = emptyFlow()

    override fun startPump(): Job = speculative.start()

    public suspend fun interrupt(newStart: E) {
        speculative.interrupt(newStart) { newTime ->
            startTime = newTime
        }
    }
}
