package space.kscience.magix.services

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import space.kscience.dataforge.meta.Meta
import space.kscience.magix.api.MagixEndpoint
import space.kscience.magix.api.MagixFormat
import space.kscience.magix.api.send
import space.kscience.magix.api.subscribe

/**
 * An interface to access distributed Magix property registry
 */
public interface MagixRegistry {
    /**
     * Request a property with name [propertyName].
     *
     * Return a property value in its generic form or null if it is not present.
     *
     * Throw exception access is denied, or request failed.
     */
    public suspend fun get(propertyName: String): Meta?
}

public interface MutableMagixRegistry {
    public suspend fun set(propertyName: String, value: Meta?, user: JsonElement?)
}

@Serializable
public sealed class MagixRegistryMessage {
    public abstract val key: String

    public companion object {
        public val format: MagixFormat<MagixRegistryMessage> = MagixFormat(serializer(), setOf("magix.registry"))
    }
}

@Serializable
@SerialName("registry.request")
public class MagixRegistryRequestMessage(
    override val key: String,
) : MagixRegistryMessage()

@Serializable
@SerialName("registry.value")
public class MagixRegistryValueMessage(
    override val key: String,
    public val value: Meta?,
) : MagixRegistryMessage()

@Serializable
@SerialName("registry.error")
public class MagixRegistryErrorMessage(
    override val key: String,
    public val errorType: String?,
    public val errorMessage: String? = null,
) : MagixRegistryMessage()

@Serializable
@SerialName("registry.modify")
public class MagixRegistryModifyMessage(
    override val key: String,
    public val value: Meta,
) : MagixRegistryMessage()

/**
 * Launch a magix registry loop service based on local registry
 */
public fun CoroutineScope.launchMagixRegistry(
    endpointName: String,
    endpoint: MagixEndpoint,
    registry: MagixRegistry,
    originFilter: Collection<String>? = null,
    targetFilter: Collection<String>? = null,
): Job = endpoint
    .subscribe(MagixRegistryMessage.format, originFilter, targetFilter)
    .onEach { (magixMessage, payload) ->
        try {
            when (payload) {
                is MagixRegistryRequestMessage -> {
                    endpoint.send(
                        MagixRegistryMessage.format,
                        MagixRegistryValueMessage(payload.key, registry.get(payload.key) ?: Meta.EMPTY),
                        source = endpointName,
                        target = magixMessage.sourceEndpoint,
                        parentId = magixMessage.id
                    )
                }

                is MagixRegistryModifyMessage if registry is MutableMagixRegistry -> {
                    registry.set(payload.key, payload.value, magixMessage.user)
                    // Broadcast updates. Do not set target
                    endpoint.send(
                        MagixRegistryMessage.format,
                        MagixRegistryValueMessage(
                            payload.key,
                            registry.get(payload.key)
                        ),
                        source = endpointName,
                        parentId = magixMessage.id
                    )
                }
                else -> {
                    //do nothing
                }
            }
        } catch (ex: Exception) {
            if (ex is CancellationException) {
                currentCoroutineContext().ensureActive()
            }
            endpoint.send(
                MagixRegistryMessage.format,
                MagixRegistryErrorMessage(payload.key, ex::class.simpleName, ex.message),
                source = endpointName,
                target = magixMessage.sourceEndpoint,
                parentId = magixMessage.id
            )
        }
    }.launchIn(this)

/**
 * Request a property with given name and return a [Flow] of pairs (sourceEndpoint, value) for each registry node on the bus.
 *
 * Flow is ordered by response receive time.
 * The subscriber can terminate the flow at any moment to stop subscription, or use it indefinitely to continue observing changes.
 * To request a single value, use Flow.first function.
 *
 * If [registryEndpoint] field is provided, send request only to given endpoint.
 *
 * @param sourceEndpoint the name of endpoint requesting a property
 */
public suspend fun MagixEndpoint.readRegistry(
    propertyName: String,
    sourceEndpoint: String,
    user: JsonElement? = null,
    registryEndpoint: String? = null,
): Flow<MagixRegistryValueMessage> = subscribe(
    MagixRegistryMessage.format,
    originFilter = registryEndpoint?.let { setOf(it) }
).filterIsInstance<MagixRegistryValueMessage>().filter {response->
    response.key == propertyName && response.value != null
}.also {
    //send the initial request after subscription
    send(
        MagixRegistryMessage.format,
        MagixRegistryRequestMessage(propertyName),
        source = sourceEndpoint,
        target = registryEndpoint,
        user = user
    )
}