package space.kscience.controls.storage

import space.kscience.dataforge.meta.*
import space.kscience.dataforge.names.getIndexedList
import space.kscience.tables.*
import kotlin.jvm.JvmName
import kotlin.reflect.KType
import kotlin.reflect.typeOf

/**
 * A meta converter for [TableHeader]
 */
public object TableHeaderMetaConverter : MetaConverter<TableHeader<Meta>> {
    public const val COLUMN_KEY: String = "column"

    public fun <T> readOrNull(source: Meta, type: KType): TableHeader<T>? {
        if (source.isEmpty()) return null
        val columns = source.getIndexedList(COLUMN_KEY)
        return columns.map { columnMeta ->
            SimpleColumnHeader<T>(
                name = columnMeta["name"].string ?: error("Column name is not specified"),
                type = type,
                meta = columnMeta["meta"] ?: Meta.EMPTY
            )
        }
    }

    override fun readOrNull(source: Meta): TableHeader<Meta>? = readOrNull(source, typeOf<Meta>())

    @JvmName("convertUntyped")
    public fun convert(obj: TableHeader<*>): Meta = Meta {
        obj.forEach { header ->
            append(COLUMN_KEY, Meta {
                "name" put header.name
                header.meta.takeIf { !it.isEmpty() }.let {
                    "meta" put header.meta
                }
            })
        }
    }

    override fun convert(obj: TableHeader<Meta>): Meta = convert(obj as TableHeader<*>)
}

/**
 * Converts tables with [Meta] cell values to and from a [Meta] representation.
 *
 * The serialized form stores the table header in the `header` node and table rows
 * as indexed `row` nodes. Each row node contains values keyed by column names.
 *
 * Deserialization requires a valid header representation. If the header is missing
 * or cannot be read, conversion returns `null`. Row entries are restored as
 * [MapRow] instances with string keys.
 *
 * Serialization preserves only values belonging to columns declared in the table
 * header. Missing row values are omitted from the resulting [Meta].
 */
public object TableMetaConverter : MetaConverter<Table<Meta>> {
    override fun readOrNull(source: Meta): Table<Meta>? {
        val header = source["header"]?.let { TableHeaderMetaConverter.readOrNull(it) } ?: return null

        val rows = source.getIndexedList("row").map { row ->
            MapRow(row.items.mapKeys { it.key.toString() })
        }
        return RowTable(header, rows)
    }

    override fun convert(obj: Table<Meta>): Meta = Meta {
        "header" put TableHeaderMetaConverter.convert(obj.headers)
        "row" putIndexed obj.rows.map { row ->
            Meta {
                obj.headers.forEach { column ->
                    row.getOrNull(column.name)?.let {
                        set(column.name, it)
                    }
                }
            }
        }
    }
}