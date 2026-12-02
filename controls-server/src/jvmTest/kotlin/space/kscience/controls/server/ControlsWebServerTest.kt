/*
 * LLM generated code: tests for controlsModule.kt with devices and storage capabilities
 */
package space.kscience.controls.server

import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.testing.testApplication
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Test
import space.kscience.controls.api.*
import space.kscience.controls.asMeta
import space.kscience.controls.manager.DeviceManager
import space.kscience.controls.manager.install
import space.kscience.controls.spec.Device
import space.kscience.controls.spec.DevicePropertySpec
import space.kscience.controls.spec.reader
import space.kscience.controls.spec.writer
import space.kscience.controls.storage.ControlsStoragePlugin
import space.kscience.controls.storage.ExportColumn
import space.kscience.controls.storage.FileDeviceMessageStorage
import space.kscience.controls.storage.WriteableDeviceMessageStorage
import space.kscience.dataforge.context.Context
import space.kscience.dataforge.io.IOPlugin
import space.kscience.dataforge.meta.Meta
import space.kscience.dataforge.meta.MetaConverter
import space.kscience.dataforge.meta.double
import space.kscience.dataforge.meta.put
import space.kscience.dataforge.meta.set
import space.kscience.dataforge.names.Name
import space.kscience.magix.api.MagixEndpoint
import java.nio.file.Files
import kotlin.io.path.pathString
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds

class ControlsWebServerTest {

    @Test
    fun testRoutes() = testApplication {
        val tempDir = Files.createTempDirectory("server-storage-test")
        val storageMeta = Meta {
            "storage" put {
                "testStorage" put {
                    "type" put "file"
                    set(FileDeviceMessageStorage.directory, tempDir.pathString)
                }
            }
        }
        val context = Context("test") {
            plugin(IOPlugin)
            plugin(DeviceManager)
            plugin(ControlsStoragePlugin, storageMeta)
        }

        val manager = context.plugins[DeviceManager] ?: error("DeviceManager not found")

        val propSpec = DevicePropertySpec(MetaConverter.double, PropertyDescriptor("prop", mutable = true))

        manager.install("test", Device(context) {
            var value = 1.0
            reader(propSpec) { value }
            writer(propSpec) { value = it }
        })

        val storagePlugin = context.plugins[ControlsStoragePlugin] ?: error("ControlsStoragePlugin not found")
        val storage = storagePlugin.storageMapping["testStorage"] as WriteableDeviceMessageStorage
        val now = Clock.System.now()
        val storedMessage = PropertyChangedMessage(
            time = now,
            sourceDevice = Name.parse("test"),
            property = "prop",
            value = 1.0.asMeta()
        )
        storage.write(storedMessage)

        application {
            controlsModule(context)
        }

        val client = createClient {
            install(ContentNegotiation) {
                json(MagixEndpoint.magixJson)
            }
            install(WebSockets)
        }

        // Test dashboard
        val dashboardResponse = client.get("/devices")
        assertEquals(HttpStatusCode.OK, dashboardResponse.status)
        assertTrue(dashboardResponse.bodyAsText().contains("Device tree dashboard"))

        // Test tree
        val treeResponse = client.get("/devices/tree?expand=true")
        assertEquals(HttpStatusCode.OK, treeResponse.status)
        val treeJson = treeResponse.bodyAsText()
        val json = Json.parseToJsonElement(treeJson).jsonObject
        assertTrue(json.containsKey("test"))

        // Test description
        val descriptionResponse = client.get("/devices/description?deviceName=test")
        assertEquals(HttpStatusCode.OK, descriptionResponse.status)

        // Test get property
        val getResponse = client.get("/devices/readProperty?deviceName=test&property=prop")
        assertEquals(HttpStatusCode.OK, getResponse.status)
        val messages = Json.decodeFromString<List<DeviceMessage>>(getResponse.bodyAsText())
        assertTrue(messages.isNotEmpty())

        // Test set property
        val setResponse = client.post("/devices/writeProperty?deviceName=test&property=prop") {
            contentType(ContentType.Application.Json)
            setBody(JsonPrimitive(2.0))
        }
        assertEquals(HttpStatusCode.OK, setResponse.status)

        // Test send
        val sendResponse = client.post("/devices/send") {
            contentType(ContentType.Application.Json)
            val message = PropertyGetMessage(
                property = "prop",
                targetDevice = Name.parse("test"),
                time = Clock.System.now()
            )
            setBody(MagixEndpoint.magixJson.encodeToString(DeviceMessage.serializer(), message))
        }
        assertEquals(HttpStatusCode.OK, sendResponse.status)

        // Test OpenAPI
        val openApiResponse = client.get("/openAPI")
        assertEquals(HttpStatusCode.OK, openApiResponse.status)

        // Test WebSocket subscribe
        client.webSocket("/devices/subscribeToProperty?deviceName=test&property=prop") {
            manager.resolveDevice("test").writeProperty("prop", 3.0.asMeta())
            var message: DeviceMessage?
            withTimeout(5.seconds) {
                while (true) {
                    val frame = incoming.receive()
                    assertTrue(frame is Frame.Text)
                    message = MagixEndpoint.magixJson.decodeFromString<DeviceMessage>(frame.readText())
                    if (message is PropertyChangedMessage && message.property == "prop" && message.value.double == 3.0) {
                        break
                    }
                }
                assertEquals("prop", message.property)
                assertEquals(3.0, message.value.double)
            }
        }

        // Test storage list
        val storageListResponse = client.get("/storage")
        assertEquals(HttpStatusCode.OK, storageListResponse.status)
        val storageListJson = Json.parseToJsonElement(storageListResponse.bodyAsText()).jsonObject
        assertTrue(storageListJson.containsKey("testStorage"))

        // Test storage read
        val storageReadResponse = client.get("/storage/testStorage/read") {
            contentType(ContentType.Application.Json)
            setBody(
                StorageReadRequest(
                    rangeFrom = now - 1.hours,
                    rangeTo = now + 1.hours,
                )
            )
        }
        assertEquals(HttpStatusCode.OK, storageReadResponse.status)
        val readMessages = Json.decodeFromString<List<DeviceMessage>>(storageReadResponse.bodyAsText())
        assertTrue(readMessages.isNotEmpty())

        // Test storage property table
        val propertyTableResponse = client.get("/storage/testStorage/propertyTable") {
            contentType(ContentType.Application.Json)
            setBody(
                StorageExportRequest(
                    rangeFrom = now - 1.hours,
                    rangeTo = now + 1.hours,
                    columns = listOf(ExportColumn(Name.parse("test"), "prop"))
                )
            )
        }
        assertEquals(HttpStatusCode.OK, propertyTableResponse.status)
    }
}
