package space.kscience.controls.server

import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.application.pluginOrNull
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.openapi.openAPI
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.response.respond
import io.ktor.server.routing.get
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.ktor.server.websocket.WebSockets
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import space.kscience.controls.api.deviceMessageFlow
import space.kscience.controls.client.magixFormat
import space.kscience.controls.manager.DeviceManager
import space.kscience.controls.storage.ControlsStoragePlugin
import space.kscience.dataforge.context.Context
import space.kscience.dataforge.meta.Meta
import space.kscience.dataforge.meta.MutableMeta
import space.kscience.dataforge.meta.put
import space.kscience.magix.api.MagixEndpoint
import space.kscience.magix.api.MagixFlowPlugin
import space.kscience.magix.api.MagixMessage
import space.kscience.magix.api.start
import space.kscience.magix.server.magixModule

/**
 * Respond with serialized Meta
 */
public suspend inline fun ApplicationCall.respondMeta(builder: MutableMeta.()-> Unit){
    respond(Meta(builder))
}


public fun Application.controlsModule(
    context: Context,
    vararg plugins: MagixFlowPlugin,
    magixEndpointName: String = "device",
    buffer: Int = 100,
) {
    install(StatusPages) {
        exception<IllegalArgumentException> { call, cause ->
            call.respond(HttpStatusCode.BadRequest, cause.message ?: "")
        }
    }
    if (pluginOrNull(WebSockets) == null) {
        install(WebSockets)
    }
    if (pluginOrNull(ContentNegotiation) == null) {
        install(ContentNegotiation) {
            json(MagixEndpoint.magixJson)
        }
    }

    val magixFlow = MutableSharedFlow<MagixMessage>(
        buffer,
        extraBufferCapacity = buffer
    )

    plugins.forEach {
        it.start(this, magixFlow)
    }

    magixModule(magixFlow)

    routing {

        //setup device data publication if device manager is present
        context.plugins[DeviceManager]?.let { deviceTree ->
            route("devices") {
                deviceTreeModule(deviceTree)
                //send device tree messages to magix
                deviceTree.deviceMessageFlow().onEach {
                    magixFlow.emit(
                        MagixMessage(
                            format = DeviceManager.magixFormat.defaultFormat,
                            payload = MagixEndpoint.magixJson.encodeToJsonElement(
                                DeviceManager.magixFormat.serializer,
                                it
                            ),
                            sourceEndpoint = magixEndpointName,
                        )
                    )
                }.launchIn(this@controlsModule)
            }
        }

        context.plugins[ControlsStoragePlugin]?.let { storagePlugin ->
            route("storage") {
                get {
                    call.respondMeta {
                        storagePlugin.storageMapping.forEach { (storageName, storage) ->
                            storageName put storage.toMeta()
                        }
                    }
                }

                storagePlugin.storageMapping.forEach { (storageName, storage) ->
                    //TODO prevent unurlable storage names?
                    route(storageName) {
                        controlsStorageModule(storage)
                    }
                }
            }
        }

        openAPI("openAPI")
    }


}