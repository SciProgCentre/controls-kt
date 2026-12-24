@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package space.kscience.controls.constructor

import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import space.kscience.controls.manager.DeviceManager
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
}
