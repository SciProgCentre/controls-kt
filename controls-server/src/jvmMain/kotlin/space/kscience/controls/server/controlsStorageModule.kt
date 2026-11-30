package space.kscience.controls.server

import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import kotlinx.coroutines.flow.toList
import kotlinx.serialization.Serializable
import space.kscience.controls.storage.DeviceMessageStorage
import space.kscience.controls.storage.ExportColumn
import space.kscience.controls.storage.TableMetaConverter
import space.kscience.controls.storage.export
import space.kscience.dataforge.meta.Meta
import space.kscience.dataforge.names.Name
import space.kscience.tables.ColumnHeader
import space.kscience.tables.Table
import space.kscience.tables.TableHeader
import kotlin.reflect.KType
import kotlin.reflect.typeOf
import kotlin.time.Duration
import kotlin.time.Instant

@Serializable
internal data class StorageExportRequest(
    val rangeFrom: Instant,
    val rangeTo: Instant,
    val minimalRowInterval: Duration = Duration.ZERO,
    val columns: List<ExportColumn>
)

@Serializable
internal data class StorageReadRequest(
    val rangeFrom: Instant,
    val rangeTo: Instant,
    val sourceDevice: Name? = null,
    val targetDevice: Name? = null,
)

/**
 * Registers storage-related controls routes on this route.
 *
 * Adds a `propertyTable` endpoint that receives a storage export request, reads matching device message data from
 * the provided storage, converts the exported table to json, and sends it as the response.
 *
 * @param storage device message storage used to export historical controls data.
 */
public fun Route.controlsStorageModule(
    storage: DeviceMessageStorage
) {

    get("propertyTable") {
        val request = call.receive<StorageExportRequest>()
        val response = storage.export(
            timeRange = request.rangeFrom..request.rangeTo,
            minimalRowInterval = request.minimalRowInterval,
            columns = request.columns
        )
        val responseAsMeta = TableMetaConverter.convert(response)

        call.respond(responseAsMeta)
    }

    get("read") {
        val request = call.receive<StorageReadRequest>()
        val response = storage.read(
            range = request.rangeFrom..request.rangeTo,
            sourceDevice = request.sourceDevice,
            targetDevice = request.targetDevice
        ).toList()

        call.respond(response)
    }
}