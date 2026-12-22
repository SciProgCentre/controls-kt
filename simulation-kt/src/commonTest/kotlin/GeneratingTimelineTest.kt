package space.kscience.simulation

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class GeneratingTimelineTest {

    private val startTime = Instant.parse("2020-01-01T00:00:00.000Z")

    @Test
    fun testInterruptStopsStaleGenerationAtNextEmission() = runTest(timeout = 30.seconds) {
        val oldGenerationStarted = CompletableDeferred<Unit>()
        val resumeOldGeneration = CompletableDeferred<Unit>()
        val newEventObserved = CompletableDeferred<Unit>()
        val generatedOrigins = mutableListOf<Int>()
        var staleGenerationContinued = false
        val timeline = GeneratingTimeline(
            origin = TimelineEvent(startTime, 0),
            lookaheadInterval = 10.seconds,
            timeOf = WithTime::time,
            coroutineContext = coroutineContext,
        ) { origin ->
            generatedOrigins.add(origin.value)
            if (origin.value == 0) {
                oldGenerationStarted.complete(Unit)
                resumeOldGeneration.await()
                emit(TimelineEvent(startTime + 1.seconds, 0))
                staleGenerationContinued = true
            } else {
                emit(TimelineEvent(startTime + 2.seconds, 1))
                emit(TimelineEvent(startTime + 3.seconds, 1))
            }
        }
        val branches = mutableListOf<Int>()
        val observer = timeline.observeEach {
            branches.add(it.value)
            if (it.value == 1) newEventObserved.complete(Unit)
        }
        val collection = launch { observer.collect(startTime + 2.seconds) }
        try {
            oldGenerationStarted.await()
            timeline.interrupt(TimelineEvent(startTime + 1.seconds, 1))
            resumeOldGeneration.complete(Unit)

            collection.join()
            newEventObserved.await()

            assertFalse(staleGenerationContinued, "the stale generation continued after emitting")
            assertEquals(listOf(0, 1), generatedOrigins)
            assertEquals(listOf(1), branches)
        } finally {
            collection.cancelAndJoin()
            observer.close()
            timeline.close()
        }
    }

    @Test
    fun testZeroLookaheadDoesNotDeadlock() = runTest(timeout = 5.seconds) {
        val timeline = GeneratingTimeline(
            origin = TimelineEvent(startTime, 0),
            lookaheadInterval = Duration.ZERO,
            timeOf = WithTime::time,
            coroutineContext = coroutineContext,
        ) { origin ->
            var step = origin.value
            var current = origin.time
            while (isActive) {
                step++
                current += 1.seconds
                emit(TimelineEvent(current, step))
            }
        }
        val seen = mutableListOf<Int>()
        val observer = timeline.observeEach { seen.add(it.value) }
        try {
            observer.collect(startTime + 2.seconds)
            assertEquals(listOf(1, 2), seen)

            observer.collect(startTime + 4.seconds)
            assertEquals(listOf(1, 2, 3, 4), seen)
        } finally {
            observer.close()
            timeline.close()
        }
    }

    @Test
    fun testInterruptPreservesDeliveredPastDropsFutureAndRejectsBeforeSealed() = runTest(timeout = 5.seconds) {
        val timeline = GeneratingTimeline(
            origin = TimelineEvent(startTime, "A"),
            lookaheadInterval = 10.seconds,
            timeOf = WithTime::time,
            coroutineContext = coroutineContext,
        ) { origin ->
            if (origin.value == "A") {
                emit(TimelineEvent(startTime + 1.seconds, "A1"))
                emit(TimelineEvent(startTime + 2.seconds, "A2"))
                emit(TimelineEvent(startTime + 3.seconds, "A3-speculative"))
                emit(TimelineEvent(startTime + 4.seconds, "A4-speculative"))
            } else {
                emit(TimelineEvent(startTime + 3.seconds, "B3"))
                emit(TimelineEvent(startTime + 4.seconds, "B4"))
            }
        }
        val seen = mutableListOf<String>()
        val observer = timeline.observeEach { seen.add(it.value) }
        try {
            observer.collect(startTime + 2.seconds)
            assertEquals(listOf("A1", "A2"), seen)

            assertFailsWith<IllegalStateException> {
                timeline.interrupt(TimelineEvent(startTime + 1.seconds, "too-early"))
            }

            timeline.interrupt(TimelineEvent(startTime + 2.seconds, "B"))
            observer.collect(startTime + 5.seconds)
            assertEquals(listOf("A1", "A2", "B3", "B4"), seen)
        } finally {
            observer.close()
            timeline.close()
        }
    }

    @Test
    fun testInterruptWithEqualOriginStartsNewGeneration() = runTest(timeout = 5.seconds) {
        var epoch = 0
        val timeline = GeneratingTimeline(
            origin = TimelineEvent(startTime, Unit),
            lookaheadInterval = 5.seconds,
            timeOf = WithTime::time,
            coroutineContext = coroutineContext,
        ) {
            val currentEpoch = ++epoch
            emit(TimelineEvent(startTime + 1.seconds, Unit))
            if (currentEpoch == 1) {
                emit(TimelineEvent(startTime + 2.seconds, Unit))
                emit(TimelineEvent(startTime + 3.seconds, Unit))
            } else {
                emit(TimelineEvent(startTime + 4.seconds, Unit))
            }
        }
        val timestamps = mutableListOf<Duration>()
        val observer = timeline.observeEach { timestamps.add(it.time - startTime) }
        try {
            observer.collect(startTime + 1.seconds)
            timeline.interrupt(TimelineEvent(startTime + 1.seconds, Unit))
            observer.collect(startTime + 5.seconds)

            assertEquals(2, epoch)
            assertEquals(listOf(1.seconds, 1.seconds, 4.seconds), timestamps)
        } finally {
            observer.close()
            timeline.close()
        }
    }

    @Test
    fun testGeneratorErrorPropagatesToObserver() = runTest(timeout = 5.seconds) {
        val timeline = GeneratingTimeline(
            origin = TimelineEvent(startTime, 0),
            lookaheadInterval = 2.seconds,
            timeOf = WithTime::time,
            coroutineContext = coroutineContext,
        ) {
            emit(TimelineEvent(startTime + 1.seconds, 1))
            throw IllegalStateException("generator failure")
        }
        val observer = timeline.observeEach { }
        try {
            val error = assertFailsWith<IllegalStateException> {
                observer.collect(startTime + 5.seconds)
            }
            assertEquals("generator failure", error.message)
        } finally {
            observer.close()
            timeline.close()
        }
    }

    @Test
    fun testInterruptTracksObserverAdvancingDuringCancelAndPreservesEpochOnInvalidInterrupt() = runTest(timeout = 5.seconds) {
        val speculativeReady = CompletableDeferred<Unit>()
        val inFinally = CompletableDeferred<Unit>()
        val releaseFinally = CompletableDeferred<Unit>()
        val timeline = GeneratingTimeline(
            origin = TimelineEvent(startTime, "A"),
            lookaheadInterval = 10.seconds,
            timeOf = WithTime::time,
            coroutineContext = coroutineContext,
        ) { origin ->
            if (origin.value == "A") {
                try {
                    emit(TimelineEvent(startTime + 1.seconds, "A1"))
                    emit(TimelineEvent(startTime + 2.seconds, "A2"))
                    emit(TimelineEvent(startTime + 3.seconds, "A3-speculative"))
                    emit(TimelineEvent(startTime + 4.seconds, "A4-speculative"))
                    speculativeReady.complete(Unit)
                    CompletableDeferred<Unit>().await()
                } finally {
                    withContext(NonCancellable) {
                        inFinally.complete(Unit)
                        releaseFinally.await()
                    }
                }
            } else {
                emit(TimelineEvent(startTime + 3.seconds, "B3"))
                emit(TimelineEvent(startTime + 4.seconds, "B4"))
            }
        }
        val seen = mutableListOf<String>()
        val observer = timeline.observeEach { seen.add(it.value) }
        try {
            observer.collect(startTime + 1.seconds)
            assertEquals(listOf("A1"), seen)
            speculativeReady.await()

            assertFailsWith<IllegalStateException> {
                timeline.interrupt(TimelineEvent(startTime, "invalid"))
            }

            val interruptJob = launch {
                timeline.interrupt(TimelineEvent(startTime + 3.seconds, "B"))
            }
            inFinally.await()
            observer.collect(startTime + 2.seconds)
            assertEquals(listOf("A1", "A2"), seen)

            releaseFinally.complete(Unit)
            interruptJob.join()

            observer.collect(startTime + 5.seconds)
            assertEquals(listOf("A1", "A2", "B3", "B4"), seen)
        } finally {
            releaseFinally.complete(Unit)
            observer.close()
            timeline.close()
        }
    }
}
