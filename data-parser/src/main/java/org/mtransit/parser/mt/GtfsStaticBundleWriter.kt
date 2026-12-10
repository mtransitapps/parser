package org.mtransit.parser.mt

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.mtransit.commons.GTFSCommons
import org.mtransit.commons.GTFSStaticBundleManifest
import org.mtransit.commons.FeatureFlags
import org.mtransit.commons.sql.SQLUtils
import org.mtransit.parser.MTLog
import org.mtransit.parser.db.SQLUtils as ParserSQLUtils
import org.mtransit.parser.mt.data.MSpec
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.sql.Connection
import java.sql.DriverManager
import java.sql.PreparedStatement
import java.util.Locale
import java.util.SortedMap
import java.util.TreeMap
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream

object GtfsStaticBundleWriter {

    private const val DB_VERSION_REGEX = "<integer name=\"gtfs_rts_db_version\">(\\d+)</integer>"
    private const val STATIC_META_FORMAT_VERSION = "format_version"
    private const val STATIC_META_SCHEMA_VERSION = "schema_version"
    private const val STATIC_META_GENERATION = "generation"
    private const val STATIC_META_DATA_VERSION = "data_version"
    private val json = Json {
        explicitNulls = true
        prettyPrint = true
    }

    @JvmStatic
    fun delete(rawDir: File, fileBase: String) {
        File(rawDir, GTFSCommons.getStaticDBFileName(fileBase)).delete()
        File(rawDir, GTFSCommons.getStaticDBManifestFileName(fileBase)).delete()
    }

    @JvmStatic
    fun write(rawDir: File, fileBase: String, mSpec: MSpec, inputUrl: String?): GTFSStaticBundleManifest {
        check(!FeatureFlags.F_PRE_FILLED_DB) {
            "F_PRE_FILLED_DB is obsolete and cannot be combined with static bundle generation"
        }
        val dbFile = File(rawDir, GTFSCommons.getStaticDBFileName(fileBase))
        val manifestFile = File(rawDir, GTFSCommons.getStaticDBManifestFileName(fileBase))
        delete(rawDir, fileBase)
        dbFile.parentFile?.mkdirs()
        val dbVersion = readDbVersion(rawDir)
        val generation = fileBase.removeSuffix("_")
            .ifBlank { "default" }
        val tableCounts: SortedMap<String, Long> = TreeMap()
        var rawPayloadBytes = 0L
        var storedPayloadBytes = 0L
        val sqliteVersion = DriverManager.getConnection("${ParserSQLUtils.JDBC_SQLITE}${dbFile.absolutePath}").use { connection ->
            connection.configureForGeneration()
            connection.insertSchema()
            connection.autoCommit = false
            connection.insertRelationalTables(rawDir, fileBase, tableCounts)
            connection.insertPayloadTables(rawDir, fileBase, tableCounts).also {
                rawPayloadBytes = it.first
                storedPayloadBytes = it.second
            }
            connection.insertStaticMeta(generation, dbVersion)
            connection.commit()
            tableCounts[GTFSCommons.T_STATIC_META] = 4L
            connection.setAutoCommit(true)
            connection.createStatement().use { it.execute("VACUUM") }
            connection.createStatement().use { it.execute("PRAGMA journal_mode=DELETE") }
            connection.getSqliteVersion()
        }
        val byteLength = Files.size(dbFile.toPath())
        val sha256 = dbFile.sha256()
        validateDb(dbFile, dbVersion, tableCounts)
        val manifest = GTFSStaticBundleManifest(
            formatVersion = GTFSCommons.STATIC_DB_FORMAT_VERSION,
            schemaVersion = GTFSCommons.STATIC_DB_SCHEMA_VERSION,
            generation = generation,
            dbVersion = dbVersion,
            firstDepartureInSec = mSpec.firstTimestampInSeconds,
            lastDepartureInSec = mSpec.lastTimestampInSeconds,
            byteLength = byteLength,
            sha256 = sha256,
            sourceUrl = inputUrl,
            tableCounts = tableCounts,
            rawPayloadBytes = rawPayloadBytes,
            storedPayloadBytes = storedPayloadBytes,
            javaVersion = System.getProperty("java.version").orEmpty(),
            sqliteVersion = sqliteVersion,
        )
        Files.writeString(manifestFile.toPath(), json.encodeToString(manifest))
        MTLog.log(
            "Wrote GTFS static DB '%s' (%d bytes, %d raw payload bytes, %d stored payload bytes).",
            dbFile,
            byteLength,
            rawPayloadBytes,
            storedPayloadBytes,
        )
        return manifest
    }

    private fun Connection.configureForGeneration() {
        createStatement().use { statement ->
            statement.execute(SQLUtils.PRAGMA_AUTO_VACUUM_NONE)
            statement.execute("PRAGMA page_size=4096")
            statement.execute("PRAGMA journal_mode=OFF")
            statement.execute("PRAGMA synchronous=OFF")
            statement.execute("PRAGMA temp_store=MEMORY")
            statement.execute("PRAGMA foreign_keys=OFF")
        }
    }

    private fun Connection.insertSchema() {
        createStatement().use { statement ->
            statement.execute(GTFSCommons.T_STATIC_META_SQL_CREATE)
            statement.execute(GTFSCommons.T_STRINGS_SQL_CREATE)
            statement.execute(GTFSCommons.T_ROUTE_SQL_CREATE)
            statement.execute(GTFSCommons.T_DIRECTION_SQL_CREATE)
            statement.execute(GTFSCommons.T_STOP_SQL_CREATE)
            statement.execute(GTFSCommons.T_DIRECTION_STOPS_SQL_CREATE)
            if (FeatureFlags.F_EXPORT_TRIP_ID) statement.execute(GTFSCommons.T_TRIP_SQL_CREATE)
            if (FeatureFlags.F_EXPORT_SERVICE_ID_INTS) statement.execute(GTFSCommons.T_SERVICE_IDS_SQL_CREATE)
            if (FeatureFlags.F_EXPORT_TRIP_ID_INTS) statement.execute(GTFSCommons.T_TRIP_IDS_SQL_CREATE)
            statement.execute(GTFSCommons.T_SERVICE_DATES_SQL_CREATE)
            statement.execute(GTFSCommons.T_SCHEDULE_STOP_SQL_CREATE)
            statement.execute(GTFSCommons.T_FREQUENCY_ROUTE_SQL_CREATE)
        }
    }

    private fun Connection.insertRelationalTables(rawDir: File, fileBase: String, counts: SortedMap<String, Long>) {
        val strings = if (FeatureFlags.F_EXPORT_STRINGS) {
            loadStrings(File(rawDir, "${fileBase}${MGenerator.GTFS_STRINGS}"))
        } else {
            emptyMap()
        }
        insertSqlFile(
            File(rawDir, "${fileBase}${MGenerator.GTFS_STRINGS}"),
            GTFSCommons.T_STRINGS,
            listOf(ColumnType.INT, ColumnType.TEXT),
            counts,
        )
        insertSqlFile(
            File(rawDir, "${fileBase}${MGenerator.GTFS_RDS_ROUTES}"),
            GTFSCommons.T_ROUTE,
            listOf(ColumnType.LONG, ColumnType.STRING_IDS, ColumnType.STRING_IDS, ColumnType.TEXT, ColumnType.INT, ColumnType.INT),
            counts,
            strings = strings,
        )
        insertSqlFile(
            File(rawDir, "${fileBase}${MGenerator.GTFS_RDS_DIRECTIONS}"),
            GTFSCommons.T_DIRECTION,
            listOf(ColumnType.LONG, ColumnType.INT, ColumnType.STRING_IDS, ColumnType.LONG),
            counts,
            strings = strings,
        )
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
            strings = strings,
        )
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
        if (FeatureFlags.F_EXPORT_TRIP_ID) {
            insertFlattenedSqlFile(
                File(rawDir, "${fileBase}${MGenerator.GTFS_RDS_TRIPS}"),
                GTFSCommons.T_TRIP,
                sameColumns = listOf(ColumnType.LONG, ColumnType.LONG, if (FeatureFlags.F_EXPORT_SERVICE_ID_INTS) ColumnType.INT else ColumnType.TEXT),
                repeatedColumns = listOf(if (FeatureFlags.F_EXPORT_TRIP_ID_INTS) ColumnType.INT else ColumnType.TEXT),
                counts = counts,
            )
        }
        if (FeatureFlags.F_EXPORT_SERVICE_ID_INTS) {
            insertSqlFile(
                File(rawDir, "${fileBase}${MGenerator.GTFS_SCHEDULE_SERVICE_IDS}"),
                GTFSCommons.T_SERVICE_IDS,
                listOf(ColumnType.INT, ColumnType.TEXT),
                counts,
            )
        }
        if (FeatureFlags.F_EXPORT_TRIP_ID_INTS) {
            insertSqlFile(
                File(rawDir, "${fileBase}${MGenerator.GTFS_SCHEDULE_TRIP_IDS}"),
                GTFSCommons.T_TRIP_IDS,
                listOf(ColumnType.INT, ColumnType.TEXT),
                counts,
            )
        }
        insertFlattenedSqlFile(
            File(rawDir, "${fileBase}${MGenerator.GTFS_SCHEDULE_SERVICE_DATES}"),
            GTFSCommons.T_SERVICE_DATES,
            sameColumns = listOf(if (FeatureFlags.F_EXPORT_SERVICE_ID_INTS) ColumnType.INT else ColumnType.TEXT),
            repeatedColumns = listOf(ColumnType.INT, ColumnType.INT),
            counts = counts,
        )
    }

    private fun Connection.insertPayloadTables(
        rawDir: File,
        fileBase: String,
        counts: SortedMap<String, Long>,
    ): Pair<Long, Long> {
        val stopStats = insertPayloadFiles(
            rawDir,
            "${fileBase}gtfs_schedule_stop_",
            GTFSCommons.T_SCHEDULE_STOP,
            GTFSCommons.T_SCHEDULE_STOP_K_ID,
        )
        val frequencyStats = insertPayloadFiles(
            rawDir,
            "${fileBase}gtfs_frequency_route_",
            GTFSCommons.T_FREQUENCY_ROUTE,
            GTFSCommons.T_FREQUENCY_ROUTE_K_ID,
        )
        counts[GTFSCommons.T_SCHEDULE_STOP] = stopStats.count
        counts[GTFSCommons.T_FREQUENCY_ROUTE] = frequencyStats.count
        return (stopStats.rawBytes + frequencyStats.rawBytes) to
            (stopStats.storedBytes + frequencyStats.storedBytes)
    }

    private fun Connection.insertStaticMeta(generation: String, dbVersion: Int) {
        prepareStatement(
            "INSERT INTO ${GTFSCommons.T_STATIC_META}(" +
                "${GTFSCommons.T_STATIC_META_K_KEY},${GTFSCommons.T_STATIC_META_K_VALUE}) VALUES (?,?)"
        ).use { statement ->
            statement.insertStaticMeta(STATIC_META_FORMAT_VERSION, GTFSCommons.STATIC_DB_FORMAT_VERSION.toString())
            statement.insertStaticMeta(STATIC_META_SCHEMA_VERSION, GTFSCommons.STATIC_DB_SCHEMA_VERSION.toString())
            statement.insertStaticMeta(STATIC_META_GENERATION, generation)
            statement.insertStaticMeta(STATIC_META_DATA_VERSION, dbVersion.toString())
        }
        createStatement().use { it.execute("PRAGMA user_version=$dbVersion") }
    }

    private fun PreparedStatement.insertStaticMeta(key: String, value: String) {
        setString(1, key)
        setString(2, value)
        executeUpdate()
    }

    private fun Connection.insertPayloadFiles(
        rawDir: File,
        prefix: String,
        table: String,
        idColumn: String,
    ): PayloadStats {
        var rawBytes = 0L
        var storedBytes = 0L
        var count = 0L
        prepareStatement("INSERT INTO $table($idColumn,encoding,payload) VALUES (?,?,?)").use { statement ->
            rawDir.listFiles()
                .orEmpty()
                .asSequence()
                .filter { it.isFile && it.name.startsWith(prefix) }
                .sortedBy { it.name }
                .forEach { file ->
                    val id = file.name.removePrefix(prefix).toLongOrNull()
                        ?: throw MTLog.Fatal("Invalid GTFS payload resource name '${file.name}'!")
                    val raw = file.readBytes()
                    val compressed = raw.deflate()
                    val payload = if (compressed.size < raw.size) compressed else raw
                    val encoding = if (payload === compressed) {
                        GTFSCommons.PAYLOAD_ENCODING_DEFLATE
                    } else {
                        GTFSCommons.PAYLOAD_ENCODING_RAW
                    }
                    statement.setLong(1, id)
                    statement.setInt(2, encoding)
                    statement.setBytes(3, payload)
                    statement.executeUpdate()
                    rawBytes += raw.size
                    storedBytes += payload.size
                    count++
                }
        }
        return PayloadStats(count, rawBytes, storedBytes)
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
    ) {
        if (!file.exists()) {
            counts[table] = 0L
            return
        }
        val columns = sameColumns + repeatedColumns
        var count = 0L
        prepareInsert(table, columns.size).use { statement ->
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

    private fun Connection.prepareInsert(
        table: String,
        columnCount: Int,
        columnNames: List<String>? = null,
    ): PreparedStatement {
        val columns = columnNames?.joinToString(prefix = "(", postfix = ")").orEmpty()
        return prepareStatement("INSERT INTO $table$columns VALUES (${List(columnCount) { "?" }.joinToString()})")
    }

    private fun PreparedStatement.bind(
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

    private fun loadStrings(file: File): Map<Int, String> {
        if (!file.exists()) return emptyMap()
        return file.readLines().associate { line ->
            val values = line.splitSqlValues()
            require(values.size == 2) { "Invalid strings row in '$file': $line" }
            values[0].toInt() to ColumnType.decodeText(values[1])
        }
    }

    private fun String.splitSqlValues(): List<String> {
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

    private fun ByteArray.deflate(): ByteArray = ByteArrayOutputStream().use { output ->
        DeflaterOutputStream(output, Deflater(Deflater.BEST_COMPRESSION)).use { deflater ->
            deflater.write(this)
        }
        output.toByteArray()
    }

    private fun validateDb(
        dbFile: File,
        expectedDbVersion: Int,
        expectedTableCounts: Map<String, Long>,
    ) {
        DriverManager.getConnection("${ParserSQLUtils.JDBC_SQLITE}${dbFile.absolutePath}").use { connection ->
            connection.createStatement().use { statement ->
                statement.executeQuery("PRAGMA integrity_check").use { cursor ->
                    check(cursor.next() && cursor.getString(1) == "ok") { "GTFS static DB integrity check failed" }
                }
                statement.executeQuery("PRAGMA user_version").use { cursor ->
                    check(cursor.next() && cursor.getInt(1) == expectedDbVersion) { "GTFS static DB version mismatch" }
                }
                expectedTableCounts.forEach { (table, expectedCount) ->
                    statement.executeQuery("SELECT COUNT(*) FROM $table").use { cursor ->
                        check(cursor.next() && cursor.getLong(1) == expectedCount) {
                            "GTFS static DB '$table' row count mismatch"
                        }
                    }
                }
            }
        }
    }

    private fun Connection.getSqliteVersion() = createStatement().use { statement ->
        statement.executeQuery("select sqlite_version()").use { cursor ->
            check(cursor.next()) { "SQLite version unavailable" }
            cursor.getString(1)
        }
    }

    private fun readDbVersion(rawDir: File): Int {
        val mainDir = rawDir.parentFile.parentFile
        val valuesFile = File(mainDir, "res/values/gtfs_rts_values.xml")
        val match = Regex(DB_VERSION_REGEX, RegexOption.IGNORE_CASE).find(valuesFile.readText())
            ?: throw MTLog.Fatal("Cannot read GTFS DB version from '$valuesFile'!")
        return match.groupValues[1].toInt()
    }

    private fun File.sha256(): String = MessageDigest.getInstance("SHA-256")
        .digest(Files.readAllBytes(toPath()))
        .joinToString("") { "%02x".format(Locale.ROOT, it) }

    private enum class ColumnType {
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

    private data class PayloadStats(
        val count: Long,
        val rawBytes: Long,
        val storedBytes: Long,
    )
}
