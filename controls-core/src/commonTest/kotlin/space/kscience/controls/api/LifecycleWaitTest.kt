@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package space.kscience.controls.api

import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import space.kscience.controls.time.ValueWithTime
import space.kscience.dataforge.context.Context
import space.kscience.dataforge.meta.Meta
import space.kscience.dataforge.names.Name
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

internal class LifecycleWaitTest {
    private class TestDevice(
        var state: LifecycleState,
        onSubscription: (TestDevice.() -> Unit)? = null,
    ) : Device {
        val events = MutableSharedFlow<DeviceMessage>()
        override val messageFlow: Flow<DeviceMessage> =
            if (onSubscription == null) events else events.onStart { onSubscription() }
        override val lifecycleState: LifecycleState get() = state
        override val propertyDescriptors: Collection<PropertyDescriptor> = emptyList()
        override val actionDescriptors: Collection<ActionDescriptor> = emptyList()
        override val context: Context get() = error("Unused")
        override val clock: Clock = Clock.System
        override val coroutineContext: CoroutineContext = EmptyCoroutineContext
        override suspend fun readProperty(propertyName: String): Meta = Meta.EMPTY
        override suspend fun writeProperty(propertyName: String, value: Meta) {}
        override fun subscribeToProperty(propertyName: String): Flow<ValueWithTime<Meta>> = emptyFlow()
        override suspend fun execute(actionName: String, argument: Meta?): Meta? = null
    }

    @Test
    fun testAlreadyReachedStateReturnsImmediately() = runTest {
        val device = TestDevice(LifecycleState.STARTED)
        withTimeout(1.seconds) { device.awaitLifecycleState(LifecycleState.STARTED) }
    }

    @Test
    fun testTransitionDuringSubscriptionIsNotMissed() = runTest {
        val device = TestDevice(LifecycleState.STOPPED) { state = LifecycleState.STARTED }
        withTimeout(1.seconds) { device.awaitLifecycleState(LifecycleState.STARTED) }
    }

    @Test
    fun testShortTransitionIsObserved() = runTest {
        val device = TestDevice(LifecycleState.STOPPED)
        var reached = false
        backgroundScope.launch {
            device.awaitLifecycleState(LifecycleState.STARTING)
            reached = true
        }
        runCurrent()
        device.state = LifecycleState.STARTING
        device.events.emit(DeviceLifeCycleMessage(Instant.DISTANT_PAST, LifecycleState.STARTING, Name.EMPTY))
        device.state = LifecycleState.STARTED
        device.events.emit(DeviceLifeCycleMessage(Instant.DISTANT_PAST, LifecycleState.STARTED, Name.EMPTY))
        runCurrent()
        assertTrue(reached)
    }

    @Test
    fun testCancellationStopsWaitingAndUnsubscribes() = runTest {
        val device = TestDevice(LifecycleState.STOPPED)
        var reached = false
        val waiter = launch {
            device.awaitLifecycleState(LifecycleState.STARTED)
            reached = true
        }
        runCurrent()
        assertTrue(waiter.isActive)
        assertEquals(1, device.events.subscriptionCount.value)

        waiter.cancelAndJoin()
        assertFalse(reached)
        assertTrue(waiter.isCancelled)
        assertEquals(0, device.events.subscriptionCount.value)
    }
}
