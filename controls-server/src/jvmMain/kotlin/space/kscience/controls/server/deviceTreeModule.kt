package space.kscience.controls.server


import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.html.respondHtml
import io.ktor.server.request.receive
import io.ktor.server.request.receiveText
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.openapi.describe
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.server.util.getValue
import io.ktor.server.websocket.webSocket
import io.ktor.utils.io.ExperimentalKtorApi
import io.ktor.websocket.Frame
import kotlinx.html.*
import kotlinx.serialization.json.*
import space.kscience.controls.api.*
import space.kscience.controls.manager.DeviceManager
import space.kscience.controls.manager.respondMessage
import space.kscience.dataforge.meta.toJson
import space.kscience.dataforge.meta.toMeta
import space.kscience.dataforge.names.Name
import space.kscience.dataforge.names.plus
import space.kscience.magix.api.MagixEndpoint
import kotlin.time.Clock


private fun JsonObjectBuilder.deviceTree(tree: DeviceTree, namePrefix: Name, expand: Boolean) {
    tree.device?.let { device ->
        put("name", namePrefix.toString())
        if (expand) {
            put("meta", device.attributes.toJson())
            put("properties", buildJsonArray {
                device.propertyDescriptors.forEach { descriptor ->
                    add(Json.encodeToJsonElement(descriptor))
                }
            })
            put("actions", buildJsonArray {
                device.actionDescriptors.forEach { actionDescriptor ->
                    add(Json.encodeToJsonElement(actionDescriptor))
                }
            })
        }
    }

    tree.children.forEach { (childName, child) ->
        put(childName, buildJsonObject {
            deviceTree(child, namePrefix + childName, expand)
        })
    }
}

public val WEB_SERVER_TARGET: Name = Name.of("@webServer")

/**
 * Registers HTTP and WebSocket endpoints that expose a [DeviceTree] through the current [Application].
 *
 * The module installs WebSockets and JSON content negotiation when they are not already installed,
 * then configures routes for dashboard rendering, OpenAPI metadata, device tree inspection,
 * message dispatching, device descriptions, property access, property updates, and subscriptions
 * to device-related events.
 *
 * @param deviceTree the device tree to expose through the server routes.
 * @param deviceNames the device names to include in the generated dashboard.
  */
@OptIn(ExperimentalKtorApi::class)
public fun Route.deviceTreeModule(
    deviceTree: DeviceTree,
    deviceNames: Collection<Name> = deviceTree.descendantDevices().keys,
) {

    get {
        call.respondHtml {
            head {
                title("Device tree dashboard")
            }
            body {
                h1 {
                    +"Device tree dashboard"
                }
                deviceNames.forEach { deviceName: Name ->
                    val device = deviceTree.resolveDevice(deviceName)
                    div {
                        id = deviceName.toString()
                        h2 { +deviceName.toString() }
                        h3 { +"Properties" }
                        ul {
                            device.propertyDescriptors.forEach { property ->
                                li {
                                    a(href = "../$deviceName/get/${property.name}") { +"${property.name}: " }
                                    code {
                                        +Json.encodeToString(property)
                                    }
                                }
                            }
                        }
                        h3 { +"Actions" }
                        ul {
                            device.actionDescriptors.forEach { action ->
                                li {
                                    +("${action.name}: ")
                                    code {
                                        +Json.encodeToString(action)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }.describe {
        description = "Device tree dashboard"
    }

    /**
     * Returns a tree of devices in a form of Json.
     */
    get("tree") {
        val expand = call.queryParameters["expand"]?.toBoolean() ?: false
        val json = buildJsonObject {
            deviceTree(deviceTree, Name.EMPTY, expand)
        }
        call.respond(json)
    }.describe {
        description = "Devices represented as a json tree"
        parameters {
            query("expand") {
                description = "If set to 'true' include device details in the tree"
                required = false
            }
        }
    }

    /**
     * Send a single message [DeviceMessage] to the [DeviceManager]
     *
     * The response contains zero, one or many [DeviceMessage] objects in a form of array.
     */
    post("send") {
        val message = call.receive<DeviceMessage>()
        val response = deviceTree.respondMessage(message)
        call.respond(response)
    }.describe {
        description = "Send a single message to the DeviceManager"
    }

    route("devices/{deviceName}") {
        //global route for the device

        /**
         * Get description for device with given name.
         *
         * Should return an array of single [DescriptionMessage]. If device not found, returns an empty array.
         * Could return [DeviceErrorMessage] in some cases
         */
        get("description") {
            val deviceName: String by call.parameters
            val name = Name.parse(deviceName)
            val request = GetDescriptionMessage(
                time = Clock.System.now(),
                sourceDevice = WEB_SERVER_TARGET,
                targetDevice = name
            )
            val response = deviceTree.respondMessage(request)
            call.respond(response)
        }.describe {
            description = "Get description for device with given name"
        }

        /**
         * Get a property value for given device. Returns an array of singe [PropertyChangedMessage].
         * If device not found, returns code 404.
         *
         * Could return one or several [DeviceErrorMessage] in case of errors
         */
        get("get/{property}") {
            val deviceName: String by call.parameters
            val property: String by call.parameters
            val request = PropertyGetMessage(
                time = Clock.System.now(),
                sourceDevice = WEB_SERVER_TARGET,
                targetDevice = Name.parse(deviceName),
                property = property,
            )

            val responses = deviceTree.respondMessage(request)
            if (responses.isNotEmpty()) {
                call.respond(responses)
            } else {
                call.respond(HttpStatusCode.NotFound)
            }
        }.describe {
            description = "Get a property value for given device"
        }

        /**
         * Tries to set value of the property.
         *
         * Should return a single [PropertyChangedMessage] in an array.
         * Returns code 404 if device is not found.
         *
         * Could return one or several [DeviceErrorMessage] in case of errors
         */
        post("set/{property}") {
            val deviceName: String by call.parameters
            val property: String by call.parameters
            val body = call.receiveText()
            val json = Json.parseToJsonElement(body)

            val request = PropertySetMessage(
                time = Clock.System.now(),
                sourceDevice = WEB_SERVER_TARGET,
                targetDevice = Name.parse(deviceName),
                property = property,
                value = json.toMeta()
            )

            val responses = deviceTree.respondMessage(request)
            if (responses.isNotEmpty()) {
                call.respond(responses)
            } else {
                call.respond(HttpStatusCode.NotFound)
            }
        }.describe {
            description = "Tries to set value of the property"
        }

        /**
         * Subscribes on changes of given property. The current value is always send first
         */
        webSocket("subscribe/{property}") {
            val deviceName: String by call.parameters
            val property: String by call.parameters
            val device = deviceTree.resolveDevice(deviceName)

            device.subscribeToProperty(property).collect { (value, time) ->
                val message = PropertyChangedMessage(
                    time = time,
                    property = property,
                    value = value,
                    sourceDevice = Name.parse(deviceName)
                )

                outgoing.send(
                    Frame.Text(
                        MagixEndpoint.magixJson.encodeToString(DeviceMessage.serializer(), message)
                    )
                )
            }
        }

    }

}
