package space.kscience.controls.storage

import kotlinx.serialization.Serializable
import space.kscience.controls.api.PropertyChangedMessage
import space.kscience.controls.time.ValueWithTime
import space.kscience.controls.toMeta
import space.kscience.dataforge.meta.Meta
import space.kscience.dataforge.names.Name
import space.kscience.dataforge.names.isEmpty
import space.kscience.tables.*
import kotlin.reflect.typeOf
import kotlin.time.Duration
import kotlin.time.Instant

/**
 * @param device The name of the device associated with the column.
 * @param property The name of the property associated with the column.
 * @param extractionPath The path to the exported node inside column value.
 * @param exportColumnName The name of column in export table.
 */
@Serializable
public data class ExportColumn(
    val device: Name,
    val property: String,
    val extractionPath: Name = Name.EMPTY,
    val exportColumnName: String = "$device/$property${if (extractionPath.isEmpty()) "" else "/$extractionPath"}",
)


/**
 * Handles the export of tabular data from multiple sources within a given time range. The exported data is
 * compiled into a table format, combining values from tag tables and device message properties.
 *
 * @param minimalRowInterval - minimal time interval between rows in the exported table.
 * @receiver The storage for device messages, used for retrieving device property changes.
 */
public suspend fun DeviceMessageStorage.export(
    timeRange: ClosedRange<Instant>,
    minimalRowInterval: Duration = Duration.ZERO,
    columns: List<ExportColumn>
): Table<Meta> {

    val events = mutableListOf<Pair<String, ValueWithTime<Meta>>>()
    val outputColumns = columns.map { it.exportColumnName }

    read<PropertyChangedMessage>(timeRange).collect { message ->
        columns.forEach { column ->
            if (message.sourceDevice == column.device && message.property == column.property) {
                events += column.exportColumnName to ValueWithTime(
                    value = message.value[column.extractionPath] ?: Meta.EMPTY,
                    time = message.time
                )
            }
        }
    }

    val timeHeader = SimpleColumnHeader<Meta>("time", typeOf<Meta>(), Meta.EMPTY)
    val headers = listOf(timeHeader) + outputColumns.map { name ->
        SimpleColumnHeader<Meta>(name, typeOf<Meta>(), Meta.EMPTY)
    }
    val outputRows = mutableListOf<Row<Meta>>()
    val currentValues = mutableMapOf<String, Meta>()
    val sortedEvents = events.sortedBy { it.second.time }
    var eventIndex = 0

    while (eventIndex < sortedEvents.size) {
        val time = sortedEvents[eventIndex].second.time
        while (eventIndex < sortedEvents.size && sortedEvents[eventIndex].second.time <= time + minimalRowInterval) {
            val (column, event) = sortedEvents[eventIndex]
            currentValues[column] = event.value
            eventIndex++
        }

        val rowValues = currentValues + (timeHeader.name to time.toMeta())
        outputRows += MapRow(rowValues)
        currentValues.clear()
    }

    return RowTable(headers, outputRows)
}