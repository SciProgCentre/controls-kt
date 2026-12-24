package space.kscience.controls.constructor

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import space.kscience.controls.api.*
import space.kscience.controls.constructor.DeviceValueStateFactory.defaultValue
import space.kscience.controls.constructor.DeviceValueStateFactory.deviceName
import space.kscience.controls.constructor.DeviceValueStateFactory.propertyName
import space.kscience.controls.manager.DeviceManager
import space.kscience.controls.manager.install
import space.kscience.dataforge.context.*
import space.kscience.dataforge.meta.Meta
import space.kscience.dataforge.meta.MetaConverter
import space.kscience.dataforge.meta.descriptors.MetaDescriptor
import space.kscience.dataforge.meta.get
import space.kscience.dataforge.meta.string
import space.kscience.dataforge.names.*

/**
 * A plugin that allows constructing value states from meta.
 */
public class ConstructorPlugin : AbstractPlugin() {

    public val deviceManager: DeviceManager by require(DeviceManager)

    public val valueStateFactories: Map<Name, ValueStateFactory> by lazy {
        context.gather(ValueStateFactory.PROVIDER_TAGET, ValueStateFactory::class)
    }

    /**
     * Resolve value state factory by full name. Short name is accepted only if it is unique.
     */
    public fun resolveValueStateFactory(type: String): ValueStateFactory? {
        valueStateFactories[type.parseAsName()]?.let { return it }
        val candidates = valueStateFactories.filterKeys { it.last().toString() == type }
        return when (candidates.size) {
            0 -> null
            1 -> candidates.values.single()
            else -> error("Value state factory type $type is ambiguous: ${candidates.keys.sortedBy { it.toString() }}")
        }
    }

    public fun buildValueState(
        attributes: Meta,
        type: String = attributes["type"]?.string ?: error("Type not specified")
    ): ValueState<Meta> = resolveValueStateFactory(type)?.build(context, attributes)
        ?: error("No value state factory for type $type. Available factories: ${valueStateFactories.keys.sortedBy { it.toString() }}")

    public fun buildValueState(
        valueStateConfiguration: ValueStateConfiguration
    ): ValueState<Meta> = buildValueState(valueStateConfiguration.attributes, valueStateConfiguration.type)

    override fun content(target: String): Map<Name, Any> = when (target) {
        ValueStateFactory.PROVIDER_TAGET -> mapOf(
            Name.of(DeviceValueStateFactory.TYPE) to DeviceValueStateFactory,
        )

        DeviceManager.DEVICE_FACTORY_TARGET -> mapOf(
            Name.of("constructor") to ConstructorDeviceFactory
        )

        else -> super.content(target)
    }

    /**
     * Create a Device (or device hub) from a serializable scheme using given value state factories
     *
     * @param fullDeviceName the full name of the device to be constructed. Used to resolve absolute paths to other devices.
     * @param rootDeviceTree the root device tree to resolve property states. If not specified, the current device tree is used.
     */
    public fun construct(
        deviceConfiguration: ConstructorDeviceConfiguration,
        fullDeviceName: Name = Name.EMPTY,
        rootDeviceTree: DeviceTree? = null,
    ): DeviceConstructor = DeviceConstructor(context, deviceConfiguration.attributes).apply {
        val rootDeviceTree = rootDeviceTree ?: this
        deviceConfiguration.devices.forEach { (name, scheme) ->
            install(
                deviceName = name,
                device = construct(
                    deviceConfiguration = scheme,
                    fullDeviceName = fullDeviceName + name,
                    rootDeviceTree = rootDeviceTree
                )
            )
        }

        deviceConfiguration.components.forEach { (name, template) ->
            val factory = deviceManager.resolveDeviceFactory(template.type)
                ?: error("Device template type ${template.type} is not registered")
            installTree(name, factory, template.attributes)
        }

        deviceConfiguration.properties.forEach { (name, propertyConfiguration) ->
            // use special construction for device property states to resolve them relative to this construction root and not the context
            if (propertyConfiguration.type == DeviceValueStateFactory.TYPE) {
                val deviceName = propertyConfiguration.attributes[deviceName]?.parseAsName()
                    ?: error("Device name is not specified")
                val propertyName = propertyConfiguration.attributes[propertyName]
                    ?: error("Property name is not specified")
                val defaultValue = propertyConfiguration.attributes[defaultValue] ?: Meta.EMPTY
                registerProperty(
                    name = name,
                    converter = MetaConverter.meta,
                    state = rootDeviceTree.resolvePropertyState(context, deviceName, propertyName, defaultValue),
                ) {
                    metadata = propertyConfiguration.attributes
                }
            } else {
                registerProperty(
                    name = name,
                    converter = MetaConverter.meta,
                    state = buildValueState(
                        attributes = propertyConfiguration.attributes,
                        type = propertyConfiguration.type,
                    ),
                ) {
                    metadata = propertyConfiguration.attributes
                }
            }
        }

        //apply bindings after all devices are created
        deviceConfiguration.bindings.forEach { binding ->
            val sourceDevice = resolveDevice(binding.sourceDevice)
            val sourceProperty = sourceDevice.propertyAsState(
                propertyName = binding.sourceProperty,
                metaConverter = MetaConverter.meta,
                initialValue = binding.defaultValue
            )
            val targetDevice = resolveDevice(binding.targetDevice) as? BoundStateHolder
                ?: error("Target device ${binding.targetDevice} is not a BoundStateHolder")
            targetDevice.bind(sourceProperty, binding.targetInput)
        }
    }

    override val tag: PluginTag get() = Companion.tag

    public companion object : PluginFactory<ConstructorPlugin> {
        override val tag: PluginTag = PluginTag("controls.constructor")

        override fun build(
            context: Context,
            meta: Meta
        ): ConstructorPlugin = ConstructorPlugin()
    }
}

/**
 * Install a Device (or device hub) from a serializable scheme using given value state factories
 */
public fun Context.install(
    name: String,
    deviceConfiguration: ConstructorDeviceConfiguration
): DeviceConstructor = install(name, request(ConstructorPlugin).construct(deviceConfiguration))

public fun DeviceManager.install(
    name: String,
    deviceConfiguration: ConstructorDeviceConfiguration
): DeviceConstructor = context.install(name, deviceConfiguration)

public fun DeviceConstructor.install(
    name: String,
    deviceConfiguration: ConstructorDeviceConfiguration
): DeviceConstructor = install(name, context.request(ConstructorPlugin).construct(deviceConfiguration))

/**
 * A [DeviceTreeFactory] implementation for a constructor device that uses [ConstructorDeviceConfiguration]
 */
public object ConstructorDeviceFactory : DeviceTreeFactory {

    override fun build(
        context: Context,
        meta: Meta
    ): DeviceTree {
        val deviceConfiguration = MetaConverter.serializable<ConstructorDeviceConfiguration>().read(meta)
        return context.request(ConstructorPlugin).construct(deviceConfiguration)
    }

    //TODO add descriptor for this
    override val descriptor: MetaDescriptor? = null

}

/**
 * Provide an existing device property state from [DeviceTree] or late-bind state and actualize it when the device is connected.
 *
 * Throw an exception if the device is connected but does not have a corresponding property
 *
 */
public fun DeviceTree.resolvePropertyState(
    context: Context,
    deviceName: Name,
    propertyName: String,
    defaultValue: Meta = Meta.EMPTY
): ValueState<Meta> {
    val existingDevice = resolveDeviceOrNull(deviceName)

    if (existingDevice != null) {
        return existingDevice.propertyAsState(propertyName, MetaConverter.meta, defaultValue)
    } else {
        context.logger.warn { "Requested property $propertyName of device $deviceName is not found. Using late-binding state instead." }
        val lateBindValueState = LateBindValueState(defaultValue)
        context.launch {
            val device = awaitStartedDevice(deviceName)
            if (device != null) {
                lateBindValueState.bind(device.propertyAsState(propertyName, MetaConverter.meta, defaultValue))
            } else {
                context.logger.error { "Device $deviceName is not found" }
            }
        }
        return lateBindValueState
    }
}

private fun CoroutineScope.watchStartedDevice(
    channel: SendChannel<Device>,
    root: DeviceTree,
    fullName: Name,
    tree: DeviceTree,
    name: Name,
): Job = launch(start = CoroutineStart.UNDISPATCHED) {
    val mutex = Mutex()
    var childJob: Job? = null
    if (name.isEmpty()) {
        var currentTarget: Device? = null
        fun attachRootLocked() {
            val target = tree.device
            if (target === currentTarget) return
            currentTarget = target
            childJob?.cancel()
            if (target == null) {
                childJob = null
            } else if (target.lifecycleState == LifecycleState.STARTED) {
                childJob = null
                if (root.resolveDeviceOrNull(fullName) === target) {
                    channel.trySend(target)
                }
            } else {
                childJob = launch {
                    target.awaitLifecycleState(LifecycleState.STARTED)
                    mutex.withLock {
                        if (isActive &&
                            currentTarget === target &&
                            tree.device === target &&
                            root.resolveDeviceOrNull(fullName) === target
                        ) {
                            channel.trySend(target)
                        }
                    }
                }
            }
        }
        launch(start = CoroutineStart.UNDISPATCHED) {
            tree.treeMessageFlow.collect { message ->
                if (message.sourceDevice == Name.EMPTY && message is DeviceTreeRootDeviceChangedMessage) {
                    mutex.withLock { attachRootLocked() }
                }
            }
        }
        mutex.withLock { attachRootLocked() }
    } else {
        val childName = name.first().toStringUnescaped()
        val tail = name.cutFirst()
        var currentChild: DeviceTree? = null
        fun attachChildLocked() {
            val child = tree.children[childName]
            if (child === currentChild) return
            currentChild = child
            childJob?.cancel()
            childJob = child?.let { watchStartedDevice(channel, root, fullName, it, tail) }
        }
        launch(start = CoroutineStart.UNDISPATCHED) {
            tree.treeMessageFlow.collect { message ->
                if (message.sourceDevice == Name.EMPTY &&
                    message is DeviceTreeChildDeviceChangedMessage &&
                    message.childDeviceName == childName
                ) {
                    mutex.withLock { attachChildLocked() }
                }
            }
        }
        mutex.withLock { attachChildLocked() }
    }
}

private suspend fun DeviceTree.awaitStartedDevice(name: Name): Device? = channelFlow {
    watchStartedDevice(channel, this@awaitStartedDevice, name, this@awaitStartedDevice, name)
}.buffer(Channel.CONFLATED).firstOrNull { candidate -> resolveDeviceOrNull(name) === candidate }

/**
 * Resolves a property state for [DeviceConstructor] subtree by its name and property name.
 */
public fun DeviceConstructor.resolvePropertyState(
    deviceName: Name,
    propertyName: String,
    defaultValue: Meta = Meta.EMPTY
): ValueState<Meta> = resolvePropertyState(context, deviceName, propertyName, defaultValue)

/**
 * Resolves a property state of context [DeviceManager] by its name and property name.
 */
public fun Context.resolvePropertyState(
    deviceName: Name,
    propertyName: String,
    defaultValue: Meta = Meta.EMPTY
): ValueState<Meta> = request(DeviceManager).resolvePropertyState(this, deviceName, propertyName, defaultValue)
