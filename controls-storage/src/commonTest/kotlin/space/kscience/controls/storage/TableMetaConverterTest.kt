/*
 * LLM generated code: Unit tests for TableMetaConverter and TableHeaderMetaConverter
 */
package space.kscience.controls.storage

import space.kscience.dataforge.meta.*
import space.kscience.tables.MapRow
import space.kscience.tables.RowTable
import space.kscience.tables.SimpleColumnHeader
import kotlin.reflect.typeOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class TableMetaConverterTest {

    @Test
    fun testTableRoundTrip() {
        val headers = listOf(
            SimpleColumnHeader<Meta>("id", typeOf<Meta>(), Meta.EMPTY),
            SimpleColumnHeader<Meta>("value", typeOf<Meta>(), Meta { "unit" put "celsius" }),
            SimpleColumnHeader<Meta>("comment", typeOf<Meta>(), Meta.EMPTY)
        )

        val rows = listOf(
            MapRow(
                mapOf(
                    "id" to Meta(1),
                    "value" to Meta(23.5),
                    "comment" to Meta("normal"),
                    "extra" to Meta("ignored")
                )
            ),
            MapRow(
                mapOf(
                    "id" to Meta(2),
                    "value" to Meta(24.0)
                )
            )
        )

        val originalTable = RowTable(headers, rows)
        val serializedMeta = TableMetaConverter.convert(originalTable)
        val deserializedTable = assertNotNull(TableMetaConverter.readOrNull(serializedMeta))

        assertEquals(originalTable.headers.size, deserializedTable.headers.size)
        for (i in originalTable.headers.indices) {
            val expectedHeader = originalTable.headers[i]
            val actualHeader = deserializedTable.headers[i]
            assertEquals(expectedHeader.name, actualHeader.name)
            assertEquals(expectedHeader.meta, actualHeader.meta)
        }

        val deserializedRows = deserializedTable.rows
        assertEquals(2, deserializedRows.size)

        assertEquals(Meta(1), deserializedRows[0].getOrNull("id"))
        assertEquals(Meta(23.5), deserializedRows[0].getOrNull("value"))
        assertEquals(Meta("normal"), deserializedRows[0].getOrNull("comment"))
        assertNull(deserializedRows[0].getOrNull("extra"))

        assertEquals(Meta(2), deserializedRows[1].getOrNull("id"))
        assertEquals(Meta(24.0), deserializedRows[1].getOrNull("value"))
        assertNull(deserializedRows[1].getOrNull("comment"))
    }

    @Test
    fun testEmptyTableRoundTrip() {
        val headers = listOf(
            SimpleColumnHeader<Meta>("columnA", typeOf<Meta>(), Meta.EMPTY),
            SimpleColumnHeader<Meta>("columnB", typeOf<Meta>(), Meta.EMPTY)
        )
        val originalTable = RowTable(headers, emptyList())
        val serialized = TableMetaConverter.convert(originalTable)
        val deserialized = assertNotNull(TableMetaConverter.readOrNull(serialized))

        assertEquals(2, deserialized.headers.size)
        assertEquals("columnA", deserialized.headers[0].name)
        assertEquals("columnB", deserialized.headers[1].name)
        assertEquals(0, deserialized.rows.size)
    }

    @Test
    fun testReadInvalidMeta() {
        assertNull(TableMetaConverter.readOrNull(Meta.EMPTY))
        assertNull(TableMetaConverter.readOrNull(Meta { "row" putIndexed listOf(Meta.EMPTY) }))
        assertNull(TableHeaderMetaConverter.readOrNull(Meta.EMPTY))
    }

    @Test
    fun testTableHeaderMetaConverterWithType() {
        val headers = listOf(
            SimpleColumnHeader<String>("name", typeOf<String>(), Meta.EMPTY),
            SimpleColumnHeader<String>("tag", typeOf<String>(), Meta { "description" put "device tag" })
        )
        val meta = TableHeaderMetaConverter.convert(headers)
        val deserialized = assertNotNull(TableHeaderMetaConverter.readOrNull<String>(meta, typeOf<String>()))

        assertEquals(2, deserialized.size)
        assertEquals("name", deserialized[0].name)
        assertEquals(typeOf<String>(), deserialized[0].type)
        assertEquals("tag", deserialized[1].name)
        assertEquals(typeOf<String>(), deserialized[1].type)
        assertEquals("device tag", deserialized[1].meta["description"].string)
    }
}
