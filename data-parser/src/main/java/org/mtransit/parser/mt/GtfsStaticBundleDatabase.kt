package org.mtransit.parser.mt

import org.mtransit.commons.FeatureFlags
import org.mtransit.commons.GTFSCommons
import org.mtransit.commons.sql.SQLUtils
import org.mtransit.parser.MTLog
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.sql.Connection
import java.sql.DriverManager
import java.sql.PreparedStatement
import java.util.Locale
import java.util.SortedMap
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import org.mtransit.parser.db.SQLUtils as ParserSQLUtils

private const val DB_VERSION_REGEX = "<integer name=\"gtfs_rts_db_version\">(\\d+)</integer>"
private const val SQLITE_PAGE_SIZE = 4096
private const val PAYLOAD_COLUMN_INDEX = 3
private const val STATIC_META_FORMAT_VERSION = "format_version"
private const val STATIC_META_SCHEMA_VERSION = "schema_version"
private const val STATIC_META_GENERATION = "generation"
private const val STATIC_META_DATA_VERSION = "data_version"

internal fun Connection.configureForGeneration() {
    createStatement().use { statement ->
        statement.execute(SQLUtils.PRAGMA_AUTO_VACUUM_NONE)
        statement.execute("PRAGMA page_size=$SQLITE_PAGE_SIZE")
        statement.execute("PRAGMA journal_mode=OFF")
        statement.execute("PRAGMA synchronous=OFF")
        statement.execute("PRAGMA temp_store=MEMORY")
        statement.execute("PRAGMA foreign_keys=OFF")
    }
}

internal fun Connection.insertSchema() {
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

internal fun Connection.insertPayloadTables(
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

internal fun Connection.insertStaticMeta(generation: String, dbVersion: Int) {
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
                val (payload, encoding) = if (compressed.size < raw.size) {
                    compressed to GTFSCommons.PAYLOAD_ENCODING_DEFLATE
                } else {
                    raw to GTFSCommons.PAYLOAD_ENCODING_RAW
                }
                statement.setLong(1, id)
                statement.setInt(2, encoding)
                statement.setBytes(PAYLOAD_COLUMN_INDEX, payload)
                statement.executeUpdate()
                rawBytes += raw.size
                storedBytes += payload.size
                count++
            }
    }
    return PayloadStats(count, rawBytes, storedBytes)
}

private fun ByteArray.deflate(): ByteArray {
    val deflater = Deflater(Deflater.BEST_COMPRESSION)
    try {
        return ByteArrayOutputStream().use { output ->
            DeflaterOutputStream(output, deflater).use { deflaterStream ->
                deflaterStream.write(this)
            }
            output.toByteArray()
        }
    } finally {
        deflater.end()
    }
}

internal fun validateDb(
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

internal fun Connection.getSqliteVersion() = createStatement().use { statement ->
    statement.executeQuery("select sqlite_version()").use { cursor ->
        check(cursor.next()) { "SQLite version unavailable" }
        cursor.getString(1)
    }
}

internal fun readDbVersion(rawDir: File): Int {
    val mainDir = rawDir.parentFile.parentFile
    val valuesFile = File(mainDir, "res/values/gtfs_rts_values.xml")
    val match = Regex(DB_VERSION_REGEX, RegexOption.IGNORE_CASE).find(valuesFile.readText())
        ?: throw MTLog.Fatal("Cannot read GTFS DB version from '$valuesFile'!")
    return match.groupValues[1].toInt()
}

private const val SHA_256 = "SHA-256"
private const val BUFFER_SIZE = 32 * 1024 // 32 KB

internal fun File.sha256(): String {
    val digest = MessageDigest.getInstance(SHA_256)
    inputStream().buffered(BUFFER_SIZE).use { input ->
        val buffer = ByteArray(BUFFER_SIZE)
        var bytesRead: Int
        while (input.read(buffer).also { bytesRead = it } != -1) {
            digest.update(buffer, 0, bytesRead)
        }
    }
    return digest.digest().toHexString()
}

private data class PayloadStats(
    val count: Long,
    val rawBytes: Long,
    val storedBytes: Long,
)
