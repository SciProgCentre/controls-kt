package space.kscience.simulation

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class ProducerTimelineTest {

    private val t0 = Instant.parse("2020-01-01T00:00:00.000Z")

    private class FlowTimeline<T>(
        startTime: Instant,
        coroutineContext: CoroutineContext = EmptyCoroutineContext,
        private val source: () -> Flow<TimelineEvent<T>>,
    ) : ProducerTimeline<TimelineEvent<T>>(
        startTime = startTime,
        timeOf = WithTime::time,
        coroutineContext = coroutineContext,
    ) {
        override fun events(): Flow<TimelineEvent<T>> = source()
    }

    @Test
    fun testCloseWithSeveralObservers() = runTest(timeout = 5.seconds) {
        val timeline = FlowTimeline<Unit>(t0) { emptyFlow() }
        val observed = mutableListOf<TimelineEvent<Unit>>()
        timeline.observeEach { observed.add(it) }
        timeline.observeEach { observed.add(it) }

        timeline.close()

        assertEquals(emptyList(), observed)
    }

    @Test
    fun testMultipleReadersAdvanceIndependentCursorsWithoutSwallowingFutureEvents() = runTest(timeout = 5.seconds) {
        var pumpCalls = 0
        val timeline = FlowTimeline(t0, coroutineContext) {
            pumpCalls++
            flowOf(
                TimelineEvent(t0 + 1.seconds, "a"),
                TimelineEvent(t0 + 2.seconds, "b"),
                TimelineEvent(t0 + 2.seconds, "c"),
                TimelineEvent(t0 + 4.seconds, "d"),
            )
        }
        val first = mutableListOf<String>()
        val second = mutableListOf<String>()
        val obs1 = timeline.observeEach { first.add(it.value) }
        val obs2 = timeline.observeEach { second.add(it.value) }
        try {
            obs1.collect(t0 + 2.seconds)
            assertEquals(listOf("a", "b", "c"), first)
            assertEquals(t0 + 2.seconds, obs1.time.value)
            assertEquals(emptyList(), second)

            obs2.collect(t0 + 1.seconds)
            assertEquals(listOf("a"), second)
            assertEquals(t0 + 1.seconds, obs2.time.value)

            obs1.collect(t0 + 5.seconds)
            obs2.collect(t0 + 5.seconds)
            assertEquals(listOf("a", "b", "c", "d"), first)
            assertEquals(listOf("a", "b", "c", "d"), second)
            assertEquals(1, pumpCalls)
        } finally {
            obs1.close()
            obs2.close()
            timeline.close()
        }
    }

    @Test
    fun testCollectCompletesOnlyAfterDeliveryAndTimeUpdate() = runTest(timeout = 5.seconds) {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val timeline = FlowTimeline(t0, coroutineContext) {
            flowOf(
                TimelineEvent(t0 + 1.seconds, 1),
                TimelineEvent(t0 + 3.seconds, 2),
            )
        }
        var delivered = 0
        val obs = timeline.observeEach {
            started.complete(Unit)
            release.await()
            delivered = it.value
        }
        try {
            val job = launch { obs.collect(t0 + 1.seconds) }
            started.await()
            assertEquals(0, delivered)
            release.complete(Unit)
            job.join()

            assertEquals(1, delivered)
            assertEquals(t0 + 1.seconds, obs.time.value)
            assertEquals(t0 + 1.seconds, timeline.time.value)
        } finally {
            obs.close()
            timeline.close()
        }
    }

    @Test
    fun testProducerErrorPropagatesToAllReaders() = runTest(timeout = 5.seconds) {
        val timeline = FlowTimeline<Int>(t0, coroutineContext) {
            flow {
                emit(TimelineEvent(t0 + 1.seconds, 1))
                throw IllegalStateException("upstream boom")
            }
        }
        val obs1 = timeline.observeEach { }
        val obs2 = timeline.observeEach { }
        try {
            val e1 = assertFailsWith<IllegalStateException> { obs1.collect(t0 + 5.seconds) }
            val e2 = assertFailsWith<IllegalStateException> { obs2.collect(t0 + 5.seconds) }
            assertEquals("upstream boom", e1.message)
            assertEquals("upstream boom", e2.message)
        } finally {
            obs1.close()
            obs2.close()
            timeline.close()
        }
    }

    @Test
    fun testClosingObserverUnblocksWaitingCollect() = runTest(timeout = 5.seconds) {
        val neverEnding = CompletableDeferred<Unit>()
        val timeline = FlowTimeline<Int>(t0, coroutineContext) {
            flow {
                neverEnding.await()
            }
        }
        val obs = timeline.observeEach { }
        try {
            val job = launch { obs.collect(t0 + 5.seconds) }
            testScheduler.runCurrent()
            obs.close()
            job.join()
        } finally {
            timeline.close()
        }
    }

    @Test
    fun testObserverCloseRacingWithCollectNeverHangs() = runTest(timeout = 5.seconds) {
        val timeline = FlowTimeline(t0, coroutineContext) {
            flowOf(
                TimelineEvent(t0 + 1.seconds, 1),
                TimelineEvent(t0 + 2.seconds, 2),
            )
        }
        try {
            // Case 1: close before collector job starts while collect is dispatched immediately
            val obsBeforeStart = timeline.observeEach { }
            val job1 = launch(start = CoroutineStart.UNDISPATCHED) {
                obsBeforeStart.collect(t0 + 2.seconds)
            }
            obsBeforeStart.close()
            job1.join()

            // Case 2: close while collector is suspended mid-delivery
            val entered = CompletableDeferred<Unit>()
            val block = CompletableDeferred<Unit>()
            val obsMidDelivery = timeline.observeEach {
                entered.complete(Unit)
                block.await()
            }
            val job2 = launch { obsMidDelivery.collect(t0 + 2.seconds) }
            entered.await()
            obsMidDelivery.close()
            job2.join()
        } finally {
            timeline.close()
        }
    }

    @Test
    fun testEarlyCollectorExitDoesNotCrashProducer() = runTest(timeout = 5.seconds) {
        val incoming = Channel<TimelineEvent<String>>(Channel.UNLIMITED)
        var producerCancelled = false
        val timeline = FlowTimeline(t0, coroutineContext) {
            flow {
                try {
                    for (event in incoming) {
                        emit(event)
                    }
                } catch (ce: CancellationException) {
                    producerCancelled = true
                    throw ce
                }
            }
        }
        val earlySeen = mutableListOf<String>()
        val activeSeen = mutableListOf<String>()
        val earlyObserver = timeline.observe {
            take(1).collect { earlySeen.add(it.value) }
        }
        val activeObserver = timeline.observeEach { activeSeen.add(it.value) }
        try {
            incoming.send(TimelineEvent(t0 + 1.seconds, "a"))
            incoming.send(TimelineEvent(t0 + 2.seconds, "b"))
            timeline.advance(t0 + 1.seconds)
            assertEquals(listOf("a"), earlySeen)
            assertEquals(listOf("a"), activeSeen)

            incoming.send(TimelineEvent(t0 + 3.seconds, "c"))
            incoming.close()

            timeline.advance(t0 + 3.seconds)
            earlyObserver.collect(t0 + 3.seconds)
            activeObserver.collect(t0 + 3.seconds)

            assertEquals(false, producerCancelled)
            assertEquals(listOf("a"), earlySeen)
            assertEquals(listOf("a", "b", "c"), activeSeen)
        } finally {
            activeObserver.close()
            timeline.close()
        }
    }

    @Test
    fun testCollectorExceptionPropagatesToCollect() = runTest(timeout = 5.seconds) {
        val timeline = FlowTimeline(t0, coroutineContext) {
            flowOf(
                TimelineEvent(t0 + 1.seconds, "a"),
                TimelineEvent(t0 + 2.seconds, "b"),
            )
        }
        val failingObserver = timeline.observeEach {
            throw IllegalStateException("boom")
        }
        val healthySeen = mutableListOf<String>()
        val healthyObserver = timeline.observeEach { healthySeen.add(it.value) }
        try {
            val error = assertFailsWith<IllegalStateException> {
                failingObserver.collect(t0 + 2.seconds)
            }
            assertEquals("boom", error.message)

            healthyObserver.collect(t0 + 2.seconds)
            assertEquals(listOf("a", "b"), healthySeen)
        } finally {
            failingObserver.close()
            healthyObserver.close()
            timeline.close()
        }
    }
}
