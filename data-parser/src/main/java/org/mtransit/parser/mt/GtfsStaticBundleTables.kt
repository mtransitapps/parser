package org.mtransit.parser.mt

import org.mtransit.commons.FeatureFlags
import org.mtransit.commons.GTFSCommons
import java.io.File
import java.sql.Connection
import java.util.SortedMap

internal fun Connection.insertRelationalTables(
    rawDir: File,
    fileBase: String,
    counts: SortedMap<String, Long>,
) {
    val notScheduleStrings = if (FeatureFlags.F_EXPORT_STRINGS) {
        loadStrings(File(rawDir, "${fileBase}${MGenerator.GTFS_STRINGS}"))
    } else {
        emptyMap()
    }
    insertStrings(rawDir, fileBase, counts)
    insertRoutes(rawDir, fileBase, counts, notScheduleStrings)
    insertDirections(rawDir, fileBase, counts, notScheduleStrings)
    insertStops(rawDir, fileBase, notScheduleStrings, counts)
    insertDirectionStops(rawDir, fileBase, counts)
    insertTrips(rawDir, fileBase, counts)
    insertServiceIds(rawDir, fileBase, counts)
    insertTripIds(rawDir, fileBase, counts)
    insertServiceDates(rawDir, fileBase, counts)
}

private fun Connection.insertStrings(
    rawDir: File,
    fileBase: String,
    counts: SortedMap<String, Long>,
) {
    insertSqlFile(
        File(rawDir, "${fileBase}${MGenerator.GTFS_STRINGS}"),
        GTFSCommons.T_STRINGS,
        listOf(ColumnType.INT, ColumnType.TEXT),
        counts,
    )
}

private fun Connection.insertRoutes(
    rawDir: File,
    fileBase: String,
    counts: SortedMap<String, Long>,
    notScheduleStrings: Map<Int, String>
) {
    insertSqlFile(
        File(rawDir, "${fileBase}${MGenerator.GTFS_RDS_ROUTES}"),
        GTFSCommons.T_ROUTE,
        listOf(
            ColumnType.LONG,
            ColumnType.STRING_IDS,
            ColumnType.STRING_IDS,
            ColumnType.TEXT,
            ColumnType.INT,
            ColumnType.INT,
        ),
        counts,
        strings = notScheduleStrings,
    )
}

private fun Connection.insertDirections(
    rawDir: File,
    fileBase: String,
    counts: SortedMap<String, Long>,
    notScheduleStrings: Map<Int, String>
) {
    insertSqlFile(
        File(rawDir, "${fileBase}${MGenerator.GTFS_RDS_DIRECTIONS}"),
        GTFSCommons.T_DIRECTION,
        listOf(ColumnType.LONG, ColumnType.INT, ColumnType.STRING_IDS, ColumnType.LONG),
        counts,
        strings = notScheduleStrings,
    )
}

private fun Connection.insertStops(
    rawDir: File,
    fileBase: String,
    notScheduleStrings: Map<Int, String>,
    counts: SortedMap<String, Long>,
) {
    insertSqlFile(
        File(rawDir, "${fileBase}${MGenerator.GTFS_RDS_STOPS}"),
        GTFSCommons.T_STOP,
        buildList {
            add(ColumnType.INT)
            add(ColumnType.TEXT)
            add(ColumnType.STRING_IDS)
            add(ColumnType.DOUBLE)
            add(ColumnType.DOUBLE)
            add(ColumnType.INT)
            add(ColumnType.INT)
            if (FeatureFlags.F_EXPORT_STOP_TIMEZONE_ID) add(ColumnType.TEXT)
        },
        counts,
        strings = notScheduleStrings,
    )
}

private fun Connection.insertDirectionStops(
    rawDir: File,
    fileBase: String,
    counts: SortedMap<String, Long>,
) {
    insertSqlFile(
        File(rawDir, "${fileBase}${MGenerator.GTFS_RDS_DIRECTION_STOPS}"),
        GTFSCommons.T_DIRECTION_STOPS,
        buildList {
            add(ColumnType.LONG)
            add(ColumnType.INT)
            add(ColumnType.INT)
            add(ColumnType.INT)
            if (FeatureFlags.F_EXPORT_DIRECTION_STOP_LAST) add(ColumnType.INT)
        },
        counts,
        buildList {
            add(GTFSCommons.T_DIRECTION_STOPS_K_DIRECTION_ID)
            add(GTFSCommons.T_DIRECTION_STOPS_K_STOP_ID)
            add(GTFSCommons.T_DIRECTION_STOPS_K_STOP_SEQUENCE)
            add(GTFSCommons.T_DIRECTION_STOPS_K_NO_PICKUP)
            if (FeatureFlags.F_EXPORT_DIRECTION_STOP_LAST) {
                add(GTFSCommons.T_DIRECTION_STOPS_K_ALWAYS_LAST_TRIP_STOP)
            }
        },
    )
}

private fun Connection.insertTrips(rawDir: File, fileBase: String, counts: SortedMap<String, Long>) {
    if (!FeatureFlags.F_EXPORT_TRIP_ID) return
    insertFlattenedSqlFile(
        File(rawDir, "${fileBase}${MGenerator.GTFS_RDS_TRIPS}"),
        GTFSCommons.T_TRIP,
        sameColumns = listOf(
            ColumnType.LONG,
            ColumnType.LONG,
            if (FeatureFlags.F_EXPORT_SERVICE_ID_INTS) ColumnType.INT else ColumnType.TEXT,
        ),
        repeatedColumns = listOf(
            if (FeatureFlags.F_EXPORT_TRIP_ID_INTS) ColumnType.INT else ColumnType.TEXT,
        ),
        counts = counts,
        columnNames = listOf(
            GTFSCommons.T_TRIP_K_ROUTE_ID,
            GTFSCommons.T_TRIP_K_DIRECTION_ID,
            GTFSCommons.T_TRIP_K_SERVICE_ID_OR_INT,
            GTFSCommons.T_TRIP_K_TRIP_ID_OR_INT,
        ),
    )
}

private fun Connection.insertServiceIds(rawDir: File, fileBase: String, counts: SortedMap<String, Long>) {
    if (!FeatureFlags.F_EXPORT_SERVICE_ID_INTS) return
    insertSqlFile(
        File(rawDir, "${fileBase}${MGenerator.GTFS_SCHEDULE_SERVICE_IDS}"),
        GTFSCommons.T_SERVICE_IDS,
        listOf(ColumnType.INT, ColumnType.TEXT),
        counts,
    )
}

private fun Connection.insertTripIds(rawDir: File, fileBase: String, counts: SortedMap<String, Long>) {
    if (!FeatureFlags.F_EXPORT_TRIP_ID_INTS) return
    insertSqlFile(
        File(rawDir, "${fileBase}${MGenerator.GTFS_SCHEDULE_TRIP_IDS}"),
        GTFSCommons.T_TRIP_IDS,
        listOf(ColumnType.INT, ColumnType.TEXT),
        counts,
    )
}

private fun Connection.insertServiceDates(
    rawDir: File,
    fileBase: String,
    counts: SortedMap<String, Long>,
) {
    insertFlattenedSqlFile(
        File(rawDir, "${fileBase}${MGenerator.GTFS_SCHEDULE_SERVICE_DATES}"),
        GTFSCommons.T_SERVICE_DATES,
        sameColumns = listOf(if (FeatureFlags.F_EXPORT_SERVICE_ID_INTS) ColumnType.INT else ColumnType.TEXT),
        repeatedColumns = listOf(ColumnType.INT, ColumnType.INT),
        counts = counts,
    )
}

private fun Connection.insertSqlFile(
    file: File,
    table: String,
    columns: List<ColumnType>,
    counts: SortedMap<String, Long>,
    columnNames: List<String>? = null,
    strings: Map<Int, String> = emptyMap(),
) {
    if (!file.exists()) {
        counts[table] = 0L
        return
    }
    var count = 0L
    prepareInsert(table, columns.size, columnNames).use { statement ->
        file.forEachLine { line ->
            statement.bind(columns, line.splitSqlValues(), strings)
            statement.executeUpdate()
            count++
        }
    }
    counts[table] = count
}

private fun Connection.insertFlattenedSqlFile(
    file: File,
    table: String,
    sameColumns: List<ColumnType>,
    repeatedColumns: List<ColumnType>,
    counts: SortedMap<String, Long>,
    columnNames: List<String>? = null,
) {
    if (!file.exists()) {
        counts[table] = 0L
        return
    }
    val columns = sameColumns + repeatedColumns
    var count = 0L
    prepareInsert(table, columns.size, columnNames).use { statement ->
        file.forEachLine { line ->
            val values = line.splitSqlValues()
            require(values.size >= columns.size && (values.size - sameColumns.size) % repeatedColumns.size == 0) {
                "Invalid flattened row in '$file': $line"
            }
            val repeated = values.drop(sameColumns.size).chunked(repeatedColumns.size)
            repeated.forEach { chunk ->
                statement.bind(columns, values.take(sameColumns.size) + chunk, emptyMap())
                statement.executeUpdate()
                count++
            }
        }
    }
    counts[table] = count
}
