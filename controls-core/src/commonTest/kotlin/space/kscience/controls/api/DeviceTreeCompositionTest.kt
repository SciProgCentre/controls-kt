@file:OptIn(ExperimentalCoroutinesApi::class)

package space.kscience.controls.api

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import space.kscience.controls.manager.DeviceManager
import space.kscience.controls.time.ValueWithTime
import space.kscience.dataforge.context.Context
import space.kscience.dataforge.context.request
import space.kscience.dataforge.meta.Meta
import space.kscience.dataforge.names.Name
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Clock
import kotlin.time.Instant

internal class DeviceTreeCompositionTest {
    private class TestDevice : Device {
        val events = MutableSharedFlow<DeviceMessage>(extraBufferCapacity = 1)
        override val messageFlow: Flow<DeviceMessage> = events
        override val propertyDescriptors: Collection<PropertyDescriptor> = emptyList()
        override val actionDescriptors: Collection<ActionDescriptor> = emptyList()
        override val context: Context get() = error("Unused")
        override val lifecycleState: LifecycleState = LifecycleState.STARTED
        override val clock: Clock = Clock.System
        override val coroutineContext: CoroutineContext = EmptyCoroutineContext
        override suspend fun readProperty(propertyName: String): Meta = Meta.EMPTY
        override suspend fun writeProperty(propertyName: String, value: Meta) {}
        override fun subscribeToProperty(propertyName: String): Flow<ValueWithTime<Meta>> = emptyFlow()
        override suspend fun execute(actionName: String, argument: Meta?): Meta? = null
    }

    @Test
    fun testDeviceAddedAfterSubscriptionIsObserved() = runTest {
        val context = Context("tree-added-after") {
            coroutineContext(backgroundScope.coroutineContext)
            plugin(DeviceManager)
        }
        val manager = context.request(DeviceManager)
        val received = mutableListOf<DeviceMessage>()
        backgroundScope.launch { manager.deviceMessageFlow().collect { received.add(it) } }
        runCurrent()

        val child = TestDevice()
        manager.registerDevice("child", child)
        runCurrent()

        val event = PropertyChangedMessage(Instant.fromEpochMilliseconds(0), "value", Meta.EMPTY)
        child.events.emit(event)
        runCurrent()
        assertEquals(listOf<DeviceMessage>(event.copy(sourceDevice = Name.of("child"))), received)
        context.close()
    }

    @Test
    fun testDeviceRegisteredDuringTreeSubscriptionIsObserved() = runTest {
        val context = Context("tree-added-during-start") {
            coroutineContext(backgroundScope.coroutineContext)
            plugin(DeviceManager)
        }
        val manager = context.request(DeviceManager)
        val child = TestDevice()
        val tree = object : DeviceTree by manager {
            override val treeMessageFlow = manager.treeMessageFlow.onStart {
                manager.registerDevice("child", child)
            }
        }
        val received = mutableListOf<DeviceMessage>()
        backgroundScope.launch { tree.deviceMessageFlow().collect { received.add(it) } }
        runCurrent()

        val event = PropertyChangedMessage(Instant.fromEpochMilliseconds(0), "value", Meta.EMPTY)
        child.events.emit(event)
        runCurrent()
        assertEquals(listOf<DeviceMessage>(event.copy(sourceDevice = Name.of("child"))), received)
        context.close()
    }

    @Test
    fun testNestedDeviceTreePrependsFullPathWithoutIntermediateLoss() = runTest {
        val leaf = TestDevice()
        val tree = DeviceTree(
            children = mapOf(
                "plant" to DeviceTree(
                    children = mapOf(
                        "unit" to DeviceTree(rootDevice = leaf),
                    ),
                ),
            ),
        )
        val received = mutableListOf<DeviceMessage>()
        backgroundScope.launch { tree.deviceMessageFlow().collect { received.add(it) } }
        runCurrent()

        val event = PropertyChangedMessage(Instant.fromEpochMilliseconds(1), "temp", Meta.EMPTY)
        leaf.events.emit(event)
        runCurrent()

        assertEquals(listOf<DeviceMessage>(event.copy(sourceDevice = Name.of("plant", "unit"))), received)
    }

    @Test
    fun testRemovingAncestorCancelsDescendantCollectors() = runTest {
        val grandchild = TestDevice()
        val treeEvents = MutableSharedFlow<DeviceTreeMessage>(extraBufferCapacity = 1)
        val mutableChildren = mutableMapOf<String, DeviceTree>(
            "group" to DeviceTree(
                children = mapOf("leaf" to DeviceTree(rootDevice = grandchild)),
            ),
        )
        val root = object : DeviceTree {
            override val device: Device? = null
            override val children: Map<String, DeviceTree> get() = mutableChildren
            override val treeMessageFlow: Flow<DeviceTreeMessage> = treeEvents
        }
        val received = mutableListOf<DeviceMessage>()
        backgroundScope.launch { root.deviceMessageFlow().collect { received.add(it) } }
        runCurrent()

        val first = PropertyChangedMessage(Instant.fromEpochMilliseconds(1), "p", Meta.EMPTY)
        grandchild.events.emit(first)
        runCurrent()
        assertEquals(listOf<DeviceMessage>(first.copy(sourceDevice = Name.of("group", "leaf"))), received)

        mutableChildren.remove("group")
        treeEvents.emit(DeviceTreeChildDeviceChangedMessage(Instant.fromEpochMilliseconds(2), "group", Name.EMPTY))
        runCurrent()

        grandchild.events.emit(PropertyChangedMessage(Instant.fromEpochMilliseconds(3), "p", Meta.EMPTY))
        runCurrent()
        assertEquals(1, received.size, "Descendant collector must be cancelled when ancestor is removed")
    }

    @Test
    fun testDuplicateRootChangeEventDoesNotResubscribeSameDevice() = runTest {
        var subscriptions = 0
        val rootDevice = TestDevice()
        val countingDevice = object : Device by rootDevice {
            override val messageFlow: Flow<DeviceMessage> = rootDevice.events.onStart { subscriptions++ }
        }
        val treeEvents = MutableSharedFlow<DeviceTreeMessage>(extraBufferCapacity = 1)
        val tree = object : DeviceTree {
            override val device: Device = countingDevice
            override val children: Map<String, DeviceTree> = emptyMap()
            override val treeMessageFlow: Flow<DeviceTreeMessage> = treeEvents
        }
        val received = mutableListOf<DeviceMessage>()
        backgroundScope.launch { tree.deviceMessageFlow().collect { received.add(it) } }
        runCurrent()
        assertEquals(1, subscriptions)

        treeEvents.emit(DeviceTreeRootDeviceChangedMessage(Instant.fromEpochMilliseconds(1), Name.EMPTY))
        runCurrent()
        assertEquals(1, subscriptions)

        val event = PropertyChangedMessage(Instant.fromEpochMilliseconds(2), "value", Meta.EMPTY)
        rootDevice.events.emit(event)
        runCurrent()
        assertEquals(listOf<DeviceMessage>(event), received)
    }
}
