package org.mtransit.parser.mt

import kotlinx.serialization.json.Json
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mtransit.commons.GTFSCommons
import org.mtransit.commons.GTFSStaticBundleManifest
import org.mtransit.parser.mt.data.MSpec
import java.io.File
import java.nio.file.Files
import java.sql.DriverManager
import java.util.TreeMap
import java.util.zip.InflaterInputStream

class GtfsStaticBundleWriterTest {

    @Test
    fun `write creates readable static database and manifest`() {
        val root = Files.createTempDirectory("gtfs-static-bundle").toFile()
        try {
            val mainDir = File(root, "app/src/main")
            val rawDir = File(mainDir, "res-current/raw").apply { mkdirs() }
            val dataDir = File(root, "data/current").apply {
                mkdirs()
                resolve("gtfs_schedule_stop_999").writeText("stale")
                resolve("keep.txt").writeText("keep")
            }
            val legacyDataDir = File(root, "app/data/res-current/raw").apply {
                mkdirs()
                resolve("current_gtfs_schedule_stop_998").writeText("old")
                resolve("keep-old.txt").writeText("keep")
            }
            File(mainDir, "res/values").apply {
                mkdirs()
                File(this, "gtfs_rts_values.xml").writeText(
                    """<resources><integer name="gtfs_rts_db_version">20261210</integer></resources>"""
                )
            }
            writeFixtureFiles(rawDir)

            val manifest = GtfsStaticBundleWriter.write(
                rawDir,
                dataDir,
                legacyDataDir,
                "current_",
                createEmptySpec(),
                "https://example/gtfs.zip",
            )
            val dbFile = File(rawDir, GTFSCommons.getStaticDBFileName("current_"))
            val manifestFile = File(rawDir, GTFSCommons.getStaticDBManifestFileName("current_"))

            assertOutputDirectoriesAndManifest(rawDir, dataDir, legacyDataDir, dbFile, manifestFile, manifest)
            assertDatabaseContents(dbFile)
        } finally {
            root.deleteRecursively()
        }
    }

    private fun createEmptySpec() = MSpec(
        agencies = emptyList(),
        stops = emptyList(),
        routes = emptyList(),
        directions = emptyList(),
        directionStops = emptyList(),
        trips = emptyList(),
        serviceDates = emptyList(),
        routeFrequencies = TreeMap(),
        firstTimestamp = 1_000L,
        lastTimestamp = 2_000L,
    )

    private fun assertOutputDirectoriesAndManifest(
        rawDir: File,
        dataDir: File,
        legacyDataDir: File,
        dbFile: File,
        manifestFile: File,
        manifest: GTFSStaticBundleManifest,
    ) {
        assertTrue(dbFile.isFile)
        assertTrue(manifestFile.isFile)
        assertEquals(
            setOf(dbFile.name, manifestFile.name, "keep.raw"),
            rawDir.listFiles().orEmpty().mapTo(mutableSetOf()) { it.name },
        )
        assertEquals(
            fixtureLegacyFileNames() + setOf("keep.txt", "gtfs_schedule_stop_998"),
            dataDir.listFiles().orEmpty().mapTo(mutableSetOf()) { it.name },
        )
        assertEquals(
            setOf("keep-old.txt"),
            legacyDataDir.listFiles().orEmpty().mapTo(mutableSetOf()) { it.name },
        )
        assertEquals(dbFile.length(), manifest.byteLength)
        assertEquals(manifest, Json.decodeFromString<GTFSStaticBundleManifest>(manifestFile.readText()))
        assertEquals(1L, manifest.tableCounts[GTFSCommons.T_ROUTE])
        assertEquals(1L, manifest.tableCounts[GTFSCommons.T_SCHEDULE_STOP])
        assertEquals(1L, manifest.tableCounts[GTFSCommons.T_FREQUENCY_ROUTE])
        assertEquals(
            "SQLite format 3\u0000",
            dbFile.inputStream().use { it.readNBytes(16).toString(Charsets.ISO_8859_1) },
        )
    }

    private fun assertDatabaseContents(dbFile: File) {
        DriverManager.getConnection("jdbc:sqlite:${dbFile.absolutePath}").use { connection ->
            connection.createStatement().use { statement ->
                statement.executeQuery("PRAGMA integrity_check").use { cursor ->
                    assertTrue(cursor.next())
                    assertEquals("ok", cursor.getString(1))
                }
                statement.executeQuery("PRAGMA journal_mode").use { cursor ->
                    assertTrue(cursor.next())
                    assertEquals("delete", cursor.getString(1))
                }
                statement.executeQuery(
                    "SELECT ${GTFSCommons.T_ROUTE_K_LONG_NAME} FROM ${GTFSCommons.T_ROUTE}"
                ).use { cursor ->
                    assertTrue(cursor.next())
                    assertEquals("Farmer's, Local", cursor.getString(1))
                }
                statement.executeQuery(
                    "SELECT ${GTFSCommons.T_SCHEDULE_STOP_K_ENCODING}," +
                        "${GTFSCommons.T_SCHEDULE_STOP_K_PAYLOAD} " +
                        "FROM ${GTFSCommons.T_SCHEDULE_STOP} WHERE ${GTFSCommons.T_SCHEDULE_STOP_K_ID}=123"
                ).use { cursor ->
                    assertTrue(cursor.next())
                    assertEquals(GTFSCommons.PAYLOAD_ENCODING_DEFLATE, cursor.getInt(1))
                    assertArrayEquals(
                        STOP_PAYLOAD,
                        InflaterInputStream(cursor.getBytes(2).inputStream()).readAllBytes(),
                    )
                }
                statement.executeQuery(
                    "SELECT ${GTFSCommons.T_TRIP_K_ROUTE_ID}," +
                        "${GTFSCommons.T_TRIP_K_DIRECTION_ID}," +
                        "${GTFSCommons.T_TRIP_K_SERVICE_ID_OR_INT}," +
                        "${GTFSCommons.T_TRIP_K_TRIP_ID_OR_INT} " +
                        "FROM ${GTFSCommons.T_TRIP} ORDER BY ${GTFSCommons.T_TRIP_K_TRIP_ID_OR_INT}"
                ).use { cursor ->
                    assertTrue(cursor.next())
                    assertEquals(1L, cursor.getLong(1))
                    assertEquals(100L, cursor.getLong(2))
                    assertEquals("SERVICE", cursor.getString(3))
                    assertEquals(10, cursor.getInt(4))
                    assertTrue(cursor.next())
                    assertEquals(11, cursor.getInt(4))
                }
                statement.executeQuery(
                    "SELECT ${GTFSCommons.T_TRIP_IDS}.${GTFSCommons.T_TRIP_IDS_K_ID} " +
                        "FROM ${GTFSCommons.T_TRIP} " +
                        "JOIN ${GTFSCommons.T_TRIP_IDS} ON " +
                        "${GTFSCommons.T_TRIP}.${GTFSCommons.T_TRIP_K_TRIP_ID_OR_INT}=" +
                        "${GTFSCommons.T_TRIP_IDS}.${GTFSCommons.T_TRIP_IDS_K_ID_INT} " +
                        "WHERE ${GTFSCommons.T_TRIP}.${GTFSCommons.T_TRIP_K_ROUTE_ID}=1 " +
                        "AND ${GTFSCommons.T_TRIP}.${GTFSCommons.T_TRIP_K_DIRECTION_ID}=100 " +
                        "ORDER BY ${GTFSCommons.T_TRIP_IDS}.${GTFSCommons.T_TRIP_IDS_K_ID_INT}"
                ).use { cursor ->
                    assertTrue(cursor.next())
                    assertEquals("TRIP-10", cursor.getString(1))
                    assertTrue(cursor.next())
                    assertEquals("TRIP-11", cursor.getString(1))
                }
            }
        }
    }

    private fun writeFixtureFiles(rawDir: File) {
        rawDir.resolve("keep.raw").writeText("keep")
        rawDir.resolve("current_${MGenerator.GTFS_STRINGS}").writeText("1,'Terminus'\n")
        rawDir.resolve("current_${MGenerator.GTFS_RDS_ROUTES}").writeText("1,'1','Farmer''s, Local','FFFFFF',10,3\n")
        rawDir.resolve("current_${MGenerator.GTFS_RDS_DIRECTIONS}").writeText("100,0,'1',1\n")
        rawDir.resolve("current_${MGenerator.GTFS_RDS_STOPS}").writeText(
            "123,'123','Main Street',45.5,-73.6,1,20\n"
        )
        rawDir.resolve("current_${MGenerator.GTFS_RDS_DIRECTION_STOPS}").writeText("100,123,1,0,1\n")
        rawDir.resolve("current_${MGenerator.GTFS_RDS_TRIPS}").writeText("1,100,'SERVICE',10,11\n")
        rawDir.resolve("current_${MGenerator.GTFS_SCHEDULE_TRIP_IDS}").writeText(
            "10,'TRIP-10'\n11,'TRIP-11'\n"
        )
        rawDir.resolve("current_${MGenerator.GTFS_SCHEDULE_SERVICE_DATES}").writeText(
            "'SERVICE',20261210,0,20261211,1\n"
        )
        rawDir.resolve("current_gtfs_schedule_stop_123").writeBytes(STOP_PAYLOAD)
        rawDir.resolve("current_gtfs_frequency_route_1").writeBytes(FREQUENCY_PAYLOAD)
    }

    private fun fixtureLegacyFileNames() = setOf(
        MGenerator.GTFS_STRINGS,
        MGenerator.GTFS_RDS_ROUTES,
        MGenerator.GTFS_RDS_DIRECTIONS,
        MGenerator.GTFS_RDS_STOPS,
        MGenerator.GTFS_RDS_DIRECTION_STOPS,
        MGenerator.GTFS_RDS_TRIPS,
        MGenerator.GTFS_SCHEDULE_TRIP_IDS,
        MGenerator.GTFS_SCHEDULE_SERVICE_DATES,
        "gtfs_schedule_stop_123",
        "gtfs_frequency_route_1",
    )

    companion object {
        private val STOP_PAYLOAD = (
            "SERVICE,100,1000,1010,1,Terminus,1\n".repeat(200)
            ).toByteArray()
        private val FREQUENCY_PAYLOAD = "SERVICE,100,60000,90000,600\n".repeat(100).toByteArray()
    }
}
