package org.mtransit.parser.mt

import kotlinx.serialization.json.Json
import org.mtransit.commons.FeatureFlags
import org.mtransit.commons.GTFSCommons
import org.mtransit.commons.GTFSStaticBundleManifest
import org.mtransit.parser.MTLog
import org.mtransit.parser.mt.data.MSpec
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.sql.DriverManager
import java.util.SortedMap
import java.util.TreeMap
import org.mtransit.parser.db.SQLUtils as ParserSQLUtils

private val json = Json {
    explicitNulls = true
    prettyPrint = true
}

private val LEGACY_RAW_FILE_NAMES = setOf(
    MGenerator.GTFS_STRINGS,
    MGenerator.GTFS_RDS_ROUTES,
    MGenerator.GTFS_RDS_DIRECTIONS,
    MGenerator.GTFS_RDS_STOPS,
    MGenerator.GTFS_RDS_DIRECTION_STOPS,
    MGenerator.GTFS_RDS_TRIPS,
    MGenerator.GTFS_SCHEDULE_SERVICE_DATES,
    MGenerator.GTFS_SCHEDULE_SERVICE_IDS,
    MGenerator.GTFS_SCHEDULE_TRIP_IDS,
)
private const val LEGACY_SCHEDULE_STOP_PREFIX = "gtfs_schedule_stop_"
private const val LEGACY_FREQUENCY_ROUTE_PREFIX = "gtfs_frequency_route_"

object GtfsStaticBundleWriter {

    @JvmStatic
    fun delete(rawDir: File, fileBase: String) {
        File(rawDir, GTFSCommons.getStaticDBFileName(fileBase)).delete()
        File(rawDir, GTFSCommons.getStaticDBManifestFileName(fileBase)).delete()
    }

    @JvmStatic
    fun write(
        rawDir: File,
        dataRawDir: File,
        fileBase: String,
        mSpec: MSpec,
        inputUrl: String?,
    ): GTFSStaticBundleManifest {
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
        moveLegacyRawFiles(rawDir, dataRawDir, fileBase)
        MTLog.log(
            "Wrote GTFS static DB '%s' (%d bytes, %d raw payload bytes, %d stored payload bytes).",
            dbFile,
            byteLength,
            rawPayloadBytes,
            storedPayloadBytes,
        )
        return manifest
    }

    @JvmStatic
    fun deleteLegacyData(dataRawDir: File, fileBase: String) {
        dataRawDir.listFiles()
            .orEmpty()
            .filter { isLegacyRawFile(it, fileBase) }
            .forEach { file ->
                check(file.delete()) { "Cannot delete legacy GTFS data file '$file'" }
            }
    }

    private fun moveLegacyRawFiles(rawDir: File, dataRawDir: File, fileBase: String) {
        val legacyFiles = rawDir.listFiles()
            .orEmpty()
            .filter { isLegacyRawFile(it, fileBase) }
        if (legacyFiles.isEmpty()) return
        dataRawDir.mkdirs()
        check(dataRawDir.isDirectory) { "Cannot create legacy GTFS data directory '$dataRawDir'" }
        deleteLegacyData(dataRawDir, fileBase)
        legacyFiles.forEach { file ->
            Files.move(
                file.toPath(),
                File(dataRawDir, file.name).toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )
        }
    }

    private fun isLegacyRawFile(file: File, fileBase: String): Boolean {
        val exactNames = LEGACY_RAW_FILE_NAMES.mapTo(mutableSetOf()) { "$fileBase$it" }
        val scheduleStopPrefix = "$fileBase$LEGACY_SCHEDULE_STOP_PREFIX"
        val frequencyRoutePrefix = "$fileBase$LEGACY_FREQUENCY_ROUTE_PREFIX"
        return file.isFile &&
            (
                file.name in exactNames ||
                    file.name.startsWith(scheduleStopPrefix) ||
                    file.name.startsWith(frequencyRoutePrefix)
                )
    }
}
