package space.kscience.simulation

import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class SharedTimelineTest {

    private val t0 = Instant.parse("2020-01-01T00:00:00.000Z")

    @Test
    fun testSequentialCollectDoesNotReplayFromBeginning() = runTest(timeout = 5.seconds) {
        val timeline = SharedTimeline<TimelineEvent<String>>(t0, WithTime::time, coroutineContext = coroutineContext)
        val seen = mutableListOf<String>()
        val obs = timeline.observeEach { seen.add(it.value) }
        try {
            timeline.emit(TimelineEvent(t0 + 1.seconds, "e1"))
            timeline.emit(TimelineEvent(t0 + 2.seconds, "e2"))
            timeline.emit(TimelineEvent(t0 + 2.seconds, "e2b"))
            timeline.emit(TimelineEvent(t0 + 3.seconds, "e3"))
            timeline.finish()

            obs.collect(t0 + 1.seconds)
            assertEquals(listOf("e1"), seen)

            obs.collect(t0 + 2.seconds)
            assertEquals(listOf("e1", "e2", "e2b"), seen)

            obs.collect(t0 + 5.seconds)
            assertEquals(listOf("e1", "e2", "e2b", "e3"), seen)
            assertEquals("e3", timeline.lastEvent?.value)
        } finally {
            obs.close()
            timeline.close()
        }
    }

    @Test
    fun testCompleteThroughAndMonotonicValidation() = runTest(timeout = 5.seconds) {
        val timeline = SharedTimeline<TimelineEvent<Int>>(t0, WithTime::time, coroutineContext = coroutineContext)
        val seen = mutableListOf<Int>()
        val obs = timeline.observeEach { seen.add(it.value) }
        try {
            timeline.emit(TimelineEvent(t0 + 2.seconds, 1))
            assertFailsWith<IllegalStateException> {
                timeline.emit(TimelineEvent(t0 + 1.seconds, 0))
            }

            timeline.completeThrough(t0 + 3.seconds)
            obs.collect(t0 + 3.seconds)
            assertEquals(listOf(1), seen)
            assertEquals(t0 + 2.seconds, obs.time.value)

            assertFailsWith<IllegalStateException> {
                timeline.emit(TimelineEvent(t0 + 3.seconds, 2))
            }

            timeline.emit(TimelineEvent(t0 + 4.seconds, 3))
            timeline.finish()
            obs.collect(t0 + 10.seconds)
            assertEquals(listOf(1, 3), seen)
        } finally {
            obs.close()
            timeline.close()
        }
    }

    @Test
    fun testBoundedBufferBackpressure() = runTest(timeout = 5.seconds) {
        val timeline = SharedTimeline<TimelineEvent<Int>>(
            startTime = t0,
            timeOf = WithTime::time,
            bufferSize = 2,
            coroutineContext = coroutineContext,
        )
        val seen = mutableListOf<Int>()
        val obs = timeline.observeEach { seen.add(it.value) }
        try {
            timeline.emit(TimelineEvent(t0 + 1.seconds, 1))
            timeline.emit(TimelineEvent(t0 + 2.seconds, 2))

            val thirdEmit = launch {
                timeline.emit(TimelineEvent(t0 + 3.seconds, 3))
                timeline.finish()
            }
            testScheduler.runCurrent()
            assertTrue(thirdEmit.isActive)

            obs.collect(t0 + 1.seconds)
            thirdEmit.join()
            obs.collect(t0 + 5.seconds)
            assertEquals(listOf(1, 2, 3), seen)
        } finally {
            obs.close()
            timeline.close()
        }
    }

    @Test
    fun testZeroBufferRendezvous() = runTest(timeout = 5.seconds) {
        val timeline = SharedTimeline<TimelineEvent<String>>(
            startTime = t0,
            timeOf = WithTime::time,
            bufferSize = 0,
            coroutineContext = coroutineContext,
        )
        val seen = mutableListOf<String>()
        val obs = timeline.observeEach { seen.add(it.value) }
        try {
            val emitJob = launch {
                timeline.emit(TimelineEvent(t0 + 1.seconds, "only"))
            }
            testScheduler.runCurrent()
            assertTrue(emitJob.isActive)

            val collectJob = launch { obs.collect(t0 + 1.seconds) }
            emitJob.join()
            timeline.completeThrough(t0 + 1.seconds)
            collectJob.join()

            assertEquals(listOf("only"), seen)
            assertEquals("only", timeline.lastEvent?.value)
        } finally {
            obs.close()
            timeline.close()
        }
    }

    @Test
    fun testConcurrentEmitsKeepMonotonicLastEvent() = runTest(timeout = 5.seconds) {
        val timeline = SharedTimeline<TimelineEvent<Int>>(
            startTime = t0,
            timeOf = WithTime::time,
            bufferSize = 1,
            coroutineContext = coroutineContext,
        )
        val seen = mutableListOf<Int>()
        val obs = timeline.observeEach { seen.add(it.value) }
        try {
            timeline.emit(TimelineEvent(t0 + 1.seconds, 1))
            assertEquals(1, timeline.lastEvent?.value)

            val emit2 = launch { timeline.emit(TimelineEvent(t0 + 2.seconds, 2)) }
            testScheduler.runCurrent()
            assertTrue(emit2.isActive)

            val emit3 = launch { timeline.emit(TimelineEvent(t0 + 3.seconds, 3)) }
            testScheduler.runCurrent()
            assertTrue(emit3.isActive)

            obs.collect(t0 + 2.seconds)
            emit2.join()
            emit3.join()
            assertEquals(3, timeline.lastEvent?.value)

            timeline.finish()
            obs.collect(t0 + 5.seconds)
            assertEquals(listOf(1, 2, 3), seen)
            assertEquals(3, timeline.lastEvent?.value)
        } finally {
            obs.close()
            timeline.close()
        }
    }
}
