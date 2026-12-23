@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package space.kscience.controls.storage

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class TimeWindowedTest {
    @Test
    fun testLiveFlowEmitsBatches() = runTest {
        val batches = withTimeout(1.seconds) {
            flow {
                emit(1)
                delay(50.milliseconds)
                emit(2)
                delay(100.milliseconds)
                emit(3)
                awaitCancellation()
            }.timeWindowed(100.milliseconds).take(2).toList()
        }
        assertEquals(listOf(listOf(1, 2), listOf(3)), batches)
    }

    @Test
    fun testFiniteFlowFlushesTailAndCompletes() = runTest {
        val batches = withTimeout(1.seconds) {
            flowOf(1, 2, 3).timeWindowed(10.seconds).toList()
        }
        assertEquals(listOf(listOf(1, 2, 3)), batches)
    }

    @Test
    fun testEmptyAndInvalidDuration() = runTest {
        assertTrue(emptyFlow<Int>().timeWindowed(100.milliseconds).toList().isEmpty())
        assertFailsWith<IllegalArgumentException> { flowOf(1).timeWindowed(Duration.ZERO) }
        assertFailsWith<IllegalArgumentException> { flowOf(1).timeWindowed((-1).milliseconds) }
    }

    @Test
    fun testFailureAndCancellationDoNotFlush() = runTest {
        val failed = mutableListOf<List<Int>>()
        assertFailsWith<IllegalStateException> {
            flow {
                emit(1)
                throw IllegalStateException("boom")
            }.timeWindowed(10.seconds).collect { failed.add(it) }
        }
        assertTrue(failed.isEmpty())

        val cancelled = mutableListOf<List<Int>>()
        val job = launch {
            flow {
                emit(1)
                awaitCancellation()
            }.timeWindowed(10.seconds).collect { cancelled.add(it) }
        }
        runCurrent()
        job.cancelAndJoin()
        assertTrue(cancelled.isEmpty())
    }

    @Test
    fun testSlowCollectorPreservesOrderAndNeverDropsTrailingBatch() = runTest {
        val received = mutableListOf<List<Int>>()
        val upstream = flow {
            emit(1)
            delay(50.milliseconds)
            emit(2)
            delay(100.milliseconds) // first window fires while downstream is slow
            emit(3)
            delay(100.milliseconds) // second window fires while downstream is slow
            emit(4)
            // complete immediately while prior window send is still suspended under backpressure
        }

        upstream.timeWindowed(100.milliseconds).collect { batch ->
            delay(250.milliseconds)
            received.add(batch)
        }

        assertEquals(listOf(1, 2, 3, 4), received.flatten())
        assertTrue(received.size >= 2, "Expected multiple ordered batches under slow collector, got $received")
    }
}
