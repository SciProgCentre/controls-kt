package space.kscience.controls.client

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import space.kscience.controls.api.*
import space.kscience.controls.manager.DeviceManager
import space.kscience.controls.spec.DevicePropertySpec
import space.kscience.controls.spec.InternalDeviceAPI
import space.kscience.controls.spec.name
import space.kscience.controls.time.ValueWithTime
import space.kscience.controls.time.clock
import space.kscience.dataforge.context.Context
import space.kscience.dataforge.context.error
import space.kscience.dataforge.context.logger
import space.kscience.dataforge.meta.Meta
import space.kscience.dataforge.misc.DFExperimental
import space.kscience.dataforge.names.Name
import space.kscience.dataforge.names.isEmpty
import space.kscience.magix.api.MagixEndpoint
import space.kscience.magix.api.send
import space.kscience.magix.api.subscribe
import kotlin.coroutines.CoroutineContext
import kotlin.time.Clock
import kotlin.uuid.Uuid

private fun stringUID() = Uuid.random().toHexString()

/**
 * A remote-accessible device that relies on connection via Magix
 * Messages from this device use [Name.EMPTY] as their source.
 */
public class DeviceClient internal constructor(
    override val context: Context,
    private val deviceName: Name,
    propertyDescriptors: Collection<PropertyDescriptor>,
    actionDescriptors: Collection<ActionDescriptor>,
    incomingFlow: Flow<DeviceMessage>,
    private val send: suspend (DeviceMessage) -> Unit,
) : CachingDevice {


    override var actionDescriptors: Collection<ActionDescriptor> = actionDescriptors
        internal set

    override var propertyDescriptors: Collection<PropertyDescriptor> = propertyDescriptors
        internal set

    override val coroutineContext: CoroutineContext = context.coroutineContext +
            SupervisorJob(context.coroutineContext[Job]) +
            CoroutineExceptionHandler { _, throwable ->
                context.logger.error(throwable) { "Error in device client" }
            }

    private val mutex = Mutex()

    private val propertyCache = HashMap<String, Meta>()

    //ignore
    override val messageFlow: Flow<DeviceMessage>
        field = incomingFlow.filter {
            it.sourceDevice == deviceName
        }.map { message ->
            when (message) {
                is PropertyChangedMessage -> mutex.withLock {
                    propertyCache[message.property] = message.value
                }

                else -> {

                }
            }
            if (deviceName.isEmpty()) message else message.changeSource { Name.EMPTY }
        }.shareIn(this, started = SharingStarted.Eagerly)


    override suspend fun readProperty(propertyName: String): Meta {
        send(
            PropertyGetMessage(clock.now(), propertyName, targetDevice = deviceName)
        )
        return messageFlow.filterIsInstance<PropertyChangedMessage>().first {
            it.property == propertyName
        }.value
    }

    override fun getCachedProperty(propertyName: String): Meta? = propertyCache[propertyName]

    override fun subscribeToProperty(propertyName: String): Flow<ValueWithTime<Meta>>  = messageFlow.filterIsInstance<PropertyChangedMessage>().filter {
        it.property == propertyName && it.sourceDevice == deviceName
    }.map {
        ValueWithTime(it.value, it.time)
    }

    override suspend fun invalidate(propertyName: String) {
        mutex.withLock {
            propertyCache.remove(propertyName)
        }
    }

    override suspend fun writeProperty(propertyName: String, value: Meta) {
        send(
            PropertySetMessage(
                time = clock.now(),
                property = propertyName,
                value = value,
                targetDevice = deviceName
            )
        )
    }

    override suspend fun execute(actionName: String, argument: Meta?): Meta? {
        val id = stringUID()
        send(
            ActionExecuteMessage(
                time = clock.now(),
                action = actionName,
                argument = argument,
                requestId = id,
                targetDevice = deviceName
            )
        )
        return messageFlow.filterIsInstance<ActionResultMessage>().first {
            it.action == actionName && it.requestId == id
        }.result
    }

    private val lifecycleStateFlow = messageFlow.filterIsInstance<DeviceLifeCycleMessage>()
        .map { it.state }.stateIn(this, started = SharingStarted.Eagerly, LifecycleState.STARTED)

    @DFExperimental
    override val lifecycleState: LifecycleState get() = lifecycleStateFlow.value

    override val clock: Clock = context.clock
}

/**
 * Connect to a remote device via this endpoint.
 *
 * @param context a [Context] to run device in
 * @param thisEndpoint the name of this endpoint
 * @param deviceEndpoint the name of endpoint in Magix to connect to
 * @param deviceName the name of device within endpoint
 */
public suspend fun MagixEndpoint.remoteDevice(
    context: Context,
    thisEndpoint: String,
    deviceEndpoint: String,
    deviceName: Name,
): DeviceClient = coroutineScope {
    val subscription = subscribe(DeviceManager.magixFormat, originFilter = listOf(deviceEndpoint))
        .map { it.second }
        .filter {
            it.sourceDevice == null || it.sourceDevice == deviceName
        }.shareIn(context, SharingStarted.Lazily, 10)

    val deferredDescriptorMessage = CompletableDeferred<DescriptionMessage>()

    launch {
        deferredDescriptorMessage.complete(
            subscription.filterIsInstance<DescriptionMessage>().first()
        )
    }

    send(
        format = DeviceManager.magixFormat,
        payload = GetDescriptionMessage(Clock.System.now(), targetDevice = deviceName),
        source = thisEndpoint,
        target = deviceEndpoint,
        id = stringUID()
    )


    val descriptionMessage = deferredDescriptorMessage.await()

    DeviceClient(
        context = context,
        deviceName = deviceName,
        propertyDescriptors = descriptionMessage.properties,
        actionDescriptors = descriptionMessage.actions,
        incomingFlow = subscription
    ) {
        send(
            format = DeviceManager.magixFormat,
            payload = it,
            source = thisEndpoint,
            target = deviceEndpoint,
            id = stringUID()
        )
    }
}

/**
 * Create a dynamic [DeviceTree] from incoming messages
 */
private class RemoteDeviceTreeState(
    val devices: Map<Name, DeviceClient> = emptyMap(),
    val children: Map<String, DeviceTree> = emptyMap(),
)

public suspend fun MagixEndpoint.remoteDeviceTree(
    context: Context,
    thisEndpoint: String,
    deviceEndpoint: String,
): DeviceTree {
    val stateFlow = MutableStateFlow(RemoteDeviceTreeState())
    val treeMessages = MutableSharedFlow<DeviceTreeMessage>(extraBufferCapacity = 64)

    val subscription = MutableSharedFlow<DeviceMessage>(extraBufferCapacity = 64)
    val upstream = subscribe(DeviceManager.magixFormat, originFilter = listOf(deviceEndpoint))
        .map { it.second }

    context.launch(start = CoroutineStart.UNDISPATCHED) {
        upstream.collect { message ->
            when (message) {
                is DeviceTreeMessage -> treeMessages.emit(message)
                is DescriptionMessage -> {
                    val name = message.sourceDevice
                    val current = stateFlow.value
                    val existing = current.devices[name]
                    if (existing != null) {
                        existing.propertyDescriptors = message.properties
                    } else {
                        val client = DeviceClient(
                            context = context,
                            deviceName = message.sourceDevice,
                            propertyDescriptors = message.properties,
                            actionDescriptors = message.actions,
                            incomingFlow = subscription
                        ) {
                            send(
                                format = DeviceManager.magixFormat,
                                payload = it,
                                source = thisEndpoint,
                                target = deviceEndpoint,
                                id = stringUID()
                            )
                        }
                        val updatedDevices = current.devices + (name to client)
                        val updatedChildren = if (name.isEmpty()) {
                            current.children
                        } else {
                            current.children + (name.toString() to DeviceTree(client))
                        }
                        stateFlow.value = RemoteDeviceTreeState(updatedDevices, updatedChildren)
                        treeMessages.emit(
                            if (name.isEmpty()) {
                                DeviceTreeRootDeviceChangedMessage(message.time, Name.EMPTY)
                            } else {
                                DeviceTreeChildDeviceChangedMessage(message.time, name.toString(), Name.EMPTY)
                            }
                        )
                    }
                }
                else -> Unit
            }
            subscription.emit(message)
        }
    }


    send(
        format = DeviceManager.magixFormat,
        payload = GetDescriptionMessage(Clock.System.now(), targetDevice = null),
        source = thisEndpoint,
        target = deviceEndpoint,
        id = stringUID()
    )

    return object : DeviceTree {
        override val device: Device? get() = stateFlow.value.devices[Name.EMPTY]
        override val children: Map<String, DeviceTree> get() = stateFlow.value.children
        override val treeMessageFlow: Flow<DeviceTreeMessage> = treeMessages
    }
}

/**
 * Request a description update for all devices on an endpoint
 */
public suspend fun MagixEndpoint.requestDeviceUpdate(
    thisEndpoint: String,
    deviceEndpoint: String,
) {
    send(
        format = DeviceManager.magixFormat,
        payload = GetDescriptionMessage(Clock.System.now()),
        source = thisEndpoint,
        target = deviceEndpoint,
        id = stringUID()
    )
}

/**
 * Subscribe on specific property of a device without creating a device
 */
public fun <T> MagixEndpoint.controlsPropertyFlow(
    endpointName: String,
    deviceName: Name,
    propertySpec: DevicePropertySpec<T>,
): Flow<T> {
    val subscription = subscribe(DeviceManager.magixFormat, originFilter = listOf(endpointName)).map { it.second }

    return subscription.filterIsInstance<PropertyChangedMessage>()
        .filter { message ->
            message.sourceDevice == deviceName && message.property == propertySpec.name
        }.map {
            propertySpec.converter.read(it.value)
        }
}

public suspend fun <T> MagixEndpoint.sendControlsPropertyChange(
    sourceEndpointName: String,
    targetEndpointName: String,
    deviceName: Name,
    propertySpec: DevicePropertySpec<T>,
    value: T,
) {
    val message = PropertySetMessage(
        Clock.System.now(),
        property = propertySpec.name,
        value = propertySpec.converter.convert(value),
        targetDevice = deviceName
    )
    send(DeviceManager.magixFormat, message, source = sourceEndpointName, target = targetEndpointName)
}

/**
 * Subscribe on property change messages together with property values
 */
public fun <T> MagixEndpoint.controlsPropertyMessageFlow(
    endpointName: String,
    deviceName: Name,
    propertySpec: DevicePropertySpec<T>,
): Flow<Pair<PropertyChangedMessage, T>> {
    val subscription = subscribe(DeviceManager.magixFormat, originFilter = listOf(endpointName)).map { it.second }

    return subscription.filterIsInstance<PropertyChangedMessage>()
        .filter { message ->
            message.sourceDevice == deviceName && message.property == propertySpec.name
        }.map {
            it to propertySpec.converter.read(it.value)
        }
}
