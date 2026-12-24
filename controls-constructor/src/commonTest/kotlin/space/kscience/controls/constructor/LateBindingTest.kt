@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package space.kscience.controls.constructor

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import space.kscience.controls.api.Device
import space.kscience.controls.api.DeviceTree
import space.kscience.controls.api.DeviceTreeChildDeviceChangedMessage
import space.kscience.controls.api.DeviceTreeMessage
import space.kscience.controls.manager.DeviceManager
import kotlin.time.Instant
import space.kscience.dataforge.context.Context
import space.kscience.dataforge.context.request
import space.kscience.dataforge.meta.MetaConverter
import space.kscience.dataforge.meta.double
import space.kscience.dataforge.names.Name
import kotlin.test.Test
import kotlin.test.assertEquals

internal class LateBindingTest {
    private class ValueDevice(context: Context, initialValue: Double) : DeviceConstructor(context) {
        val value = registerVirtualProperty("value", initialValue, MetaConverter.double)
    }

    @Test
    fun testLateBindStartedDevice() = runTest {
        val context = Context("late-bind-started") {
            coroutineContext(backgroundScope.coroutineContext)
            plugin(DeviceManager)
        }
        val manager = context.request(DeviceManager)
        val child = ValueDevice(context, 3.0)
        child.start()

        val resolved = manager.resolvePropertyState(context, Name.of("child"), "value")
        runCurrent()
        manager.registerDevice("child", child)
        runCurrent()

        assertEquals(3.0, resolved.value.double)
        context.close()
    }

    @Test
    fun testLateBindInstalledChild() = runTest {
        val context = Context("late-bind-child") {
            coroutineContext(backgroundScope.coroutineContext)
        }
        val root = DeviceConstructor(context)
        root.start()
        val resolved = root.resolvePropertyState(Name.of("child"), "value")
        runCurrent()

        val child = ValueDevice(context, 1.0)
        root.installTree("child", child)
        runCurrent()

        assertEquals(1.0, resolved.value.double)
        child.value.value = 2.0
        assertEquals(2.0, resolved.value.double)
        context.close()
    }

    @Test
    fun testLateBindNestedDevice() = runTest {
        val rootContext = Context("late-bind-root") {
            coroutineContext(backgroundScope.coroutineContext)
            plugin(DeviceManager)
        }
        val groupContext = Context("late-bind-group") {
            coroutineContext(backgroundScope.coroutineContext)
            plugin(DeviceManager)
        }
        val root = rootContext.request(DeviceManager)
        val group = groupContext.request(DeviceManager)
        root.registerDeviceTree("group", group)

        val resolved = root.resolvePropertyState(rootContext, Name.of("group", "leaf"), "value")
        runCurrent()

        val leaf = ValueDevice(groupContext, 7.0)
        leaf.start()
        group.registerDevice("leaf", leaf)
        runCurrent()

        assertEquals(7.0, resolved.value.double)
        groupContext.close()
        rootContext.close()
    }

    @Test
    fun testLateBindSurvivesReplacedIntermediateNode() = runTest {
        val rootContext = Context("late-bind-replace-root") {
            coroutineContext(backgroundScope.coroutineContext)
            plugin(DeviceManager)
        }
        val groupAContext = Context("late-bind-replace-a") {
            coroutineContext(backgroundScope.coroutineContext)
            plugin(DeviceManager)
        }
        val groupBContext = Context("late-bind-replace-b") {
            coroutineContext(backgroundScope.coroutineContext)
            plugin(DeviceManager)
        }
        val root = rootContext.request(DeviceManager)
        val groupA = groupAContext.request(DeviceManager)
        val groupB = groupBContext.request(DeviceManager)
        root.registerDeviceTree("group", groupA)

        val resolved = root.resolvePropertyState(rootContext, Name.of("group", "leaf"), "value")
        runCurrent()

        root.registerDeviceTree("group", groupB)
        runCurrent()

        val leaf = ValueDevice(groupBContext, 9.0)
        leaf.start()
        groupB.registerDevice("leaf", leaf)
        runCurrent()

        assertEquals(9.0, resolved.value.double)
        groupBContext.close()
        groupAContext.close()
        rootContext.close()
    }

    @Test
    fun testLateBindIgnoresReplacedStoppedDevice() = runTest {
        val context = Context("late-bind-replaced-stopped") {
            coroutineContext(backgroundScope.coroutineContext)
            plugin(DeviceManager)
        }
        val manager = context.request(DeviceManager)
        val resolved = manager.resolvePropertyState(context, Name.of("child"), "value")
        runCurrent()

        val first = ValueDevice(context, 1.0)
        manager.registerDevice("child", first)
        runCurrent()

        val second = ValueDevice(context, 5.0)
        manager.registerDevice("child", second)
        runCurrent()

        first.start()
        runCurrent()
        assertEquals(null, resolved.value.double)

        second.start()
        runCurrent()
        assertEquals(5.0, resolved.value.double)
        context.close()
    }

    @Test
    fun testLateBindIgnoresDetachedSubtreeDeviceBeforeParentNotification() = runTest {
        val context = Context("late-bind-detached-subtree") {
            coroutineContext(backgroundScope.coroutineContext)
            plugin(DeviceManager)
        }
        val groupAContext = Context("late-bind-detached-a") {
            coroutineContext(backgroundScope.coroutineContext)
            plugin(DeviceManager)
        }
        val groupBContext = Context("late-bind-detached-b") {
            coroutineContext(backgroundScope.coroutineContext)
            plugin(DeviceManager)
        }
        val groupA = groupAContext.request(DeviceManager)
        val groupB = groupBContext.request(DeviceManager)
        val rootEvents = MutableSharedFlow<DeviceTreeMessage>(extraBufferCapacity = 4)
        val mutableChildren = mutableMapOf<String, DeviceTree>("group" to groupA)
        val root = object : DeviceTree {
            override val device: Device? = null
            override val children: Map<String, DeviceTree> get() = mutableChildren
            override val treeMessageFlow: Flow<DeviceTreeMessage> = rootEvents
        }

        val resolved = root.resolvePropertyState(context, Name.of("group", "leaf"), "value")
        runCurrent()

        val detachedLeaf = ValueDevice(groupAContext, 1.0)
        groupA.registerDevice("leaf", detachedLeaf)
        runCurrent()

        // Detach groupA before parent treeMessageFlow notification is delivered.
        mutableChildren["group"] = groupB
        detachedLeaf.start()
        runCurrent()
        assertEquals(null, resolved.value.double)

        rootEvents.emit(DeviceTreeChildDeviceChangedMessage(Instant.fromEpochMilliseconds(1), "group", Name.EMPTY))
        runCurrent()

        val liveLeaf = ValueDevice(groupBContext, 11.0)
        liveLeaf.start()
        groupB.registerDevice("leaf", liveLeaf)
        runCurrent()

        assertEquals(11.0, resolved.value.double)
        groupBContext.close()
        groupAContext.close()
        context.close()
    }

    @Test
    fun testLateBindResolvesFinalDeviceAfterManyRapidReplacements() = runTest {
        val context = Context("late-bind-rapid-replace") {
            coroutineContext(backgroundScope.coroutineContext)
            plugin(DeviceManager)
        }
        val manager = context.request(DeviceManager)
        val resolved = manager.resolvePropertyState(context, Name.of("child"), "value")
        runCurrent()

        repeat(80) { index ->
            val device = ValueDevice(context, index.toDouble())
            device.start()
            manager.registerDevice("child", device)
        }
        runCurrent()

        assertEquals(79.0, resolved.value.double)
        context.close()
    }

    @Test
    fun testLateBindStaleSubtreeSignalDoesNotOverwriteLiveDevice() = runTest {
        val context = Context("late-bind-stale-signal") {
            coroutineContext(backgroundScope.coroutineContext)
            plugin(DeviceManager)
        }
        val groupAContext = Context("late-bind-stale-a") {
            coroutineContext(backgroundScope.coroutineContext)
            plugin(DeviceManager)
        }
        val groupBContext = Context("late-bind-stale-b") {
            coroutineContext(backgroundScope.coroutineContext)
            plugin(DeviceManager)
        }
        val groupA = groupAContext.request(DeviceManager)
        val groupB = groupBContext.request(DeviceManager)
        val rootEvents = MutableSharedFlow<DeviceTreeMessage>(extraBufferCapacity = 4)
        val mutableChildren = mutableMapOf<String, DeviceTree>("group" to groupA)
        val root = object : DeviceTree {
            override val device: Device? = null
            override val children: Map<String, DeviceTree> get() = mutableChildren
            override val treeMessageFlow: Flow<DeviceTreeMessage> = rootEvents
        }

        val resolved = root.resolvePropertyState(context, Name.of("group", "leaf"), "value")
        runCurrent()

        val staleLeaf = ValueDevice(groupAContext, 1.0)
        groupA.registerDevice("leaf", staleLeaf)
        runCurrent()

        // Replace groupA with groupB (with started liveLeaf), then also start staleLeaf before draining events.
        val liveLeaf = ValueDevice(groupBContext, 17.0)
        liveLeaf.start()
        groupB.registerDevice("leaf", liveLeaf)
        mutableChildren["group"] = groupB
        rootEvents.emit(DeviceTreeChildDeviceChangedMessage(Instant.fromEpochMilliseconds(1), "group", Name.EMPTY))
        staleLeaf.start()
        runCurrent()

        assertEquals(17.0, resolved.value.double)
        groupBContext.close()
        groupAContext.close()
        context.close()
    }

    @Test
    fun testLateBindResolvesRestartAfterDiscardedStartedSignal() = runTest {
        val context = Context("late-bind-restart") {
            coroutineContext(backgroundScope.coroutineContext)
            plugin(DeviceManager)
        }
        val manager = context.request(DeviceManager)
        val resolved = manager.resolvePropertyState(context, Name.of("child"), "value")
        runCurrent()

        val child = ValueDevice(context, 13.0)
        manager.registerDevice("child", child)
        runCurrent()

        // Start and immediately stop before the late-binding consumer drains the signal.
        child.start()
        child.stop()
        runCurrent()
        assertEquals(null, resolved.value.double)

        // Restart the same attached device without replacing it in the tree.
        child.start()
        runCurrent()
        assertEquals(13.0, resolved.value.double)
        context.close()
    }
}
