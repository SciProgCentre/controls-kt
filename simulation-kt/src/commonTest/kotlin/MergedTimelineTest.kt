package space.kscience.simulation

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class MergedTimelineTest {

    private val t0 = Instant.parse("2020-01-01T00:00:00.000Z")

    @Test
    fun testDeterministicTieBreakAndMultiStepCollect() = runTest(timeout = 5.seconds) {
        val left = SharedTimeline<TimelineEvent<String>>(t0, WithTime::time, coroutineContext = coroutineContext)
        val right = SharedTimeline<TimelineEvent<String>>(t0, WithTime::time, coroutineContext = coroutineContext)
        val merged = MergedTimeline(listOf(left, right), WithTime::time, coroutineContext)
        val seen = mutableListOf<String>()
        val obs = merged.observeEach { seen.add(it.value) }
        try {
            left.emit(TimelineEvent(t0 + 1.seconds, "L1"))
            left.emit(TimelineEvent(t0 + 2.seconds, "L2a"))
            left.emit(TimelineEvent(t0 + 2.seconds, "L2b"))
            left.emit(TimelineEvent(t0 + 4.seconds, "L4"))
            left.finish()

            right.emit(TimelineEvent(t0 + 2.seconds, "R2a"))
            right.emit(TimelineEvent(t0 + 2.seconds, "R2b"))
            right.emit(TimelineEvent(t0 + 3.seconds, "R3"))
            right.finish()

            obs.collect(t0 + 2.seconds)
            assertEquals(listOf("L1", "L2a", "L2b", "R2a", "R2b"), seen)
            assertEquals(t0 + 2.seconds, obs.time.value)

            obs.collect(t0 + 5.seconds)
            assertEquals(listOf("L1", "L2a", "L2b", "R2a", "R2b", "R3", "L4"), seen)
            assertEquals(t0 + 4.seconds, merged.time.value)
        } finally {
            obs.close()
            merged.close()
            left.close()
            right.close()
        }
    }

    @Test
    fun testEmptyTimelinesListHandlesCollectAndAdvance() = runTest(timeout = 5.seconds) {
        val merged = MergedTimeline<TimelineEvent<Int>>(emptyList(), WithTime::time, coroutineContext)
        val seen = mutableListOf<Int>()
        val obs = merged.observeEach { seen.add(it.value) }
        try {
            assertEquals(Instant.DISTANT_PAST, merged.time.value)
            obs.collect(t0 + 5.seconds)
            merged.advance(t0 + 10.seconds)
            assertEquals(emptyList(), seen)
        } finally {
            obs.close()
            merged.close()
        }
    }

    @Test
    fun testCloseClosesAllChildObservers() = runTest(timeout = 5.seconds) {
        var closedCount = 0
        fun trackingTimeline(delegate: Timeline<TimelineEvent<Int>>) = object : Timeline<TimelineEvent<Int>> by delegate {
            override suspend fun observe(collector: suspend Flow<TimelineEvent<Int>>.() -> Unit): TimelineObserver {
                val inner = delegate.observe(collector)
                return object : TimelineObserver by inner {
                    override val time: StateFlow<Instant> get() = inner.time
                    override fun close() {
                        closedCount++
                        inner.close()
                    }
                }
            }
        }

        val s1 = SharedTimeline<TimelineEvent<Int>>(t0, WithTime::time, coroutineContext = coroutineContext)
        val s2 = SharedTimeline<TimelineEvent<Int>>(t0, WithTime::time, coroutineContext = coroutineContext)
        val merged = MergedTimeline(listOf(trackingTimeline(s1), trackingTimeline(s2)), WithTime::time, coroutineContext)
        val obs = merged.observeEach { }
        try {
            obs.close()
            assertEquals(2, closedCount)
        } finally {
            merged.close()
            s1.close()
            s2.close()
        }
    }
}
