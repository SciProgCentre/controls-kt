package space.kscience.simulation

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Instant

internal class SpeculativeGeneration<E : Any>(
    initialOrigin: E,
    private val lookaheadInterval: Duration,
    private val timeOf: (E) -> Instant,
    private val scope: CoroutineScope,
    private val log: TimelineCursorLog<E>,
    private val timelineTime: StateFlow<Instant>,
    private val activeDemands: StateFlow<Map<Long, Instant>>,
    private val generator: suspend TimelineCollector<E>.(E) -> Unit,
) {
    private val epochMutex = Mutex()
    private val generationFlow = MutableStateFlow(0L)
    private var currentOrigin: E = initialOrigin
    private var activeJob: Job? = null
    private var started: Boolean = false

    fun start(): Job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
        epochMutex.withLock {
            if (!started) {
                started = true
                activeJob = launchEpochLocked(generationFlow.value, currentOrigin)
            }
        }
    }

    suspend fun interrupt(newStart: E, onStartTimeChanged: (Instant) -> Unit) = epochMutex.withLock {
        val newTime = timeOf(newStart)
        val preSealed = log.sealedThrough()
        check(newTime >= preSealed) {
            "Can't interrupt generating timeline at $newTime before sealed time $preSealed"
        }
        val nextGeneration = generationFlow.value + 1L
        generationFlow.value = nextGeneration
        val previous = activeJob
        activeJob = null
        previous?.cancelAndJoin()
        log.truncateForInterrupt(newTime)
        currentOrigin = newStart
        onStartTimeChanged(newTime)
        if (started) {
            activeJob = launchEpochLocked(nextGeneration, newStart)
        }
    }

    private fun launchEpochLocked(epoch: Long, origin: E): Job = scope.launch {
        val collector = object : TimelineCollector<E> {
            override val time: StateFlow<Instant> get() = timelineTime
            override var lastEvent: E? = origin

            override suspend fun emit(value: E) {
                if (generationFlow.value != epoch) throw CancellationException("Generation $epoch superseded")
                val eventTime = timeOf(value)
                lastEvent = value
                log.append(value, eventTime, enforceMonotonic = true)
                awaitLookahead(eventTime, epoch)
            }
        }
        try {
            collector.generator(origin)
            if (generationFlow.value == epoch) log.finish()
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            if (generationFlow.value == epoch) log.fail(t)
        }
    }

    private suspend fun awaitLookahead(eventTime: Instant, epoch: Long) {
        if (lookaheadInterval.isInfinite()) return
        combine(timelineTime, activeDemands, generationFlow) { observed, demands, gen ->
            gen != epoch || eventTime <= maxOf(observed, demands.values.maxOrNull() ?: observed) + lookaheadInterval
        }.first { it }
        if (generationFlow.value != epoch) throw CancellationException("Generation $epoch superseded")
    }
}
