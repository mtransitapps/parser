package org.mtransit.parser.mt

import org.mtransit.commons.GTFSCommons
import java.io.File
import java.sql.Connection
import java.sql.PreparedStatement

internal fun Connection.prepareInsert(
    table: String,
    columnCount: Int,
    columnNames: List<String>? = null,
): PreparedStatement {
    val columns = columnNames?.joinToString(prefix = "(", postfix = ")").orEmpty()
    return prepareStatement("INSERT INTO $table$columns VALUES (${List(columnCount) { "?" }.joinToString()})")
}

internal fun PreparedStatement.bind(
    columns: List<ColumnType>,
    values: List<String>,
    strings: Map<Int, String>,
) {
    require(columns.size == values.size) {
        "Expected ${columns.size} columns, got ${values.size}: $values"
    }
    columns.forEachIndexed { index, type ->
        val parameterIndex = index + 1
        val value = values[index]
        if (value.equals("NULL", ignoreCase = true)) {
            setObject(parameterIndex, null)
        } else {
            type.bind(this, parameterIndex, value, strings)
        }
    }
}

internal fun loadStrings(file: File): Map<Int, String> {
    if (!file.isFile) return emptyMap()
    return buildMap {
        file.forEachLine { line ->
            if (line.isBlank()) return@forEachLine
            val values = line.splitSqlValues()
            require(values.size == 2) { "Invalid strings row in '$file': $line" }
            val id = requireNotNull(values[0].toIntOrNull()) {
                "Invalid string ID '${values[0]}' in '$file': $line"
            }
            put(id, ColumnType.decodeText(values[1]))
        }
    }
}

internal fun String.splitSqlValues(): List<String> {
    val result = mutableListOf<String>()
    var quoted = false
    var start = 0
    var index = 0
    while (index < length) {
        when (this[index]) {
            '\'' -> {
                if (quoted && index + 1 < length && this[index + 1] == '\'') {
                    index++
                } else {
                    quoted = !quoted
                }
            }

            ',' -> if (!quoted) {
                result += substring(start, index).trim()
                start = index + 1
            }
        }
        index++
    }
    require(!quoted) { "Unterminated SQL string: '$this'" }
    result += substring(start).trim()
    return result
}

internal enum class ColumnType {
    INT,
    LONG,
    DOUBLE,
    TEXT,
    STRING_IDS;

    fun bind(
        statement: PreparedStatement,
        index: Int,
        value: String,
        strings: Map<Int, String>,
    ) {
        when (this) {
            INT -> statement.setInt(index, value.toInt())
            LONG -> statement.setLong(index, value.toLong())
            DOUBLE -> statement.setDouble(index, value.toDouble())
            TEXT -> statement.setString(index, decodeText(value))
            STRING_IDS -> {
                val resolved = decodeText(value)
                    .split(GTFSCommons.STRINGS_SEPARATOR)
                    .joinToString(GTFSCommons.STRINGS_SEPARATOR) {
                        strings[it.toIntOrNull()] ?: it
                    }
                statement.setString(index, resolved)
            }
        }
    }

    companion object {
        fun decodeText(value: String) = value.removeSurrounding("'").replace("''", "'")
    }
}
