package space.kscience.simulation

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class TreeTimelineTest {

    private val t0 = Instant.parse("2020-01-01T00:00:00.000Z")

    @Test
    fun testBasicForkFlowsToParentButNotBackToChild() = runTest(timeout = 5.seconds) {
        val root = TreeTimeline<TimelineEvent<String>>(t0, WithTime::time, coroutineContext)
        val child = root.fork()
        val rootSeen = mutableListOf<String>()
        val childSeen = mutableListOf<String>()
        val rootObs = root.observeEach { rootSeen.add(it.value) }
        val childObs = child.observeEach { childSeen.add(it.value) }
        try {
            root.emit(TimelineEvent(t0 + 1.seconds, "root-1"))
            child.emit(TimelineEvent(t0 + 2.seconds, "child-2"))
            root.emit(TimelineEvent(t0 + 3.seconds, "root-3"))
            root.finish()

            rootObs.collect(t0 + 5.seconds)
            childObs.collect(t0 + 5.seconds)

            assertEquals(listOf("root-1", "child-2", "root-3"), rootSeen)
            assertEquals(listOf("child-2"), childSeen)
        } finally {
            rootObs.close()
            childObs.close()
            root.close()
        }
    }

    @Test
    fun testNestedForkMergesChronologically() = runTest(timeout = 5.seconds) {
        val root = TreeTimeline<TimelineEvent<String>>(t0, WithTime::time, coroutineContext)
        val child = root.fork()
        val grandchild = child.fork()
        val rootSeen = mutableListOf<String>()
        val childSeen = mutableListOf<String>()
        val rootObs = root.observeEach { rootSeen.add(it.value) }
        val childObs = child.observeEach { childSeen.add(it.value) }
        try {
            root.emit(TimelineEvent(t0 + 1.seconds, "root"))
            grandchild.emit(TimelineEvent(t0 + 2.seconds, "grandchild"))
            child.emit(TimelineEvent(t0 + 3.seconds, "child"))
            root.finish()

            rootObs.collect(t0 + 5.seconds)
            childObs.collect(t0 + 5.seconds)

            assertEquals(listOf("root", "grandchild", "child"), rootSeen)
            assertEquals(listOf("grandchild", "child"), childSeen)
        } finally {
            rootObs.close()
            childObs.close()
            root.close()
        }
    }

    @Test
    fun testForkDuringCollectAndRejectPastEmit() = runTest(timeout = 5.seconds) {
        val root = TreeTimeline<TimelineEvent<String>>(t0, WithTime::time, coroutineContext)
        var spawned: TreeTimeline<TimelineEvent<String>>? = null
        val seen = mutableListOf<String>()
        val obs = root.observeEach { event ->
            seen.add(event.value)
            if (event.value == "trigger") {
                spawned = root.fork()
            }
        }
        try {
            root.emit(TimelineEvent(t0 + 2.seconds, "trigger"))
            root.completeThrough(t0 + 2.seconds)
            obs.collect(t0 + 2.seconds)

            val child = requireNotNull(spawned)
            assertEquals(t0 + 2.seconds, child.time.value)
            assertFailsWith<IllegalStateException> {
                child.emit(TimelineEvent(t0 + 1.seconds, "too-early"))
            }

            child.emit(TimelineEvent(t0 + 3.seconds, "from-child"))
            root.emit(TimelineEvent(t0 + 4.seconds, "after"))
            root.finish()

            obs.collect(t0 + 5.seconds)
            assertEquals(listOf("trigger", "from-child", "after"), seen)
        } finally {
            obs.close()
            root.close()
        }
    }

    @Test
    fun testForkAfterCloseThrows() = runTest(timeout = 5.seconds) {
        val root = TreeTimeline<TimelineEvent<String>>(t0, WithTime::time, coroutineContext)
        root.close()
        assertFailsWith<IllegalStateException> {
            root.fork()
        }
    }
}
