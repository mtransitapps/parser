package org.mtransit.parser.mt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.mtransit.commons.GTFSCommons
import org.mtransit.parser.mt.data.MSpec
import java.io.File
import java.nio.file.Files
import java.util.TreeMap

class GtfsStaticBundleStmSmokeTest {

    @Test
    fun `STM generated resources build valid static bundle`() {
        val agencyDir = System.getenv(AGENCY_DIR_ENV)
            ?.takeIf { it.isNotBlank() }
            ?.let(::File)
        assumeTrue("Set $AGENCY_DIR_ENV to run the STM size smoke test", agencyDir?.isDirectory == true)
        val source = requireNotNull(agencyDir)
        val root = Files.createTempDirectory("gtfs-static-stm").toFile()
        try {
            val mainDir = File(root, "app/src/main")
            val rawSource = File(source, "app-android/src/main/res-current/raw")
            val rawDir = File(mainDir, "res-current/raw")
            val dataDir = File(root, "data/current")
            val legacyDataDir = File(root, "app/data/res-current/raw")
            assertTrue(rawSource.isDirectory)
            val sourceStopFileCount = rawSource.listFiles()
                .orEmpty()
                .count { it.isFile && it.name.startsWith("current_gtfs_schedule_stop_") }
            rawSource.copyRecursively(rawDir)
            File(source, "app-android/src/main/res/values/gtfs_rts_values.xml").copyTo(
                File(mainDir, "res/values/gtfs_rts_values.xml").apply {
                    parentFile.mkdirs()
                },
                overwrite = true,
            )
            val spec = MSpec(
                agencies = emptyList(),
                stops = emptyList(),
                routes = emptyList(),
                directions = emptyList(),
                directionStops = emptyList(),
                trips = emptyList(),
                serviceDates = emptyList(),
                routeFrequencies = TreeMap(),
                firstTimestamp = 1_700_000_000_000L,
                lastTimestamp = 1_800_000_000_000L,
            )

            val manifest = GtfsStaticBundleWriter.write(rawDir, dataDir, legacyDataDir, "current_", spec, null)
            val dbFile = File(rawDir, GTFSCommons.getStaticDBFileName("current_"))

            assertEquals(manifest.byteLength, dbFile.length())
            assertTrue(sourceStopFileCount > 1_000)
            assertEquals(sourceStopFileCount.toLong(), manifest.tableCounts[GTFSCommons.T_SCHEDULE_STOP])
            assertTrue(manifest.storedPayloadBytes < manifest.rawPayloadBytes / 2)
            println("STM_GTFS_STATIC_DB_BYTES=${manifest.byteLength}")
            println("STM_GTFS_RAW_PAYLOAD_BYTES=${manifest.rawPayloadBytes}")
            println("STM_GTFS_STORED_PAYLOAD_BYTES=${manifest.storedPayloadBytes}")
        } finally {
            root.deleteRecursively()
        }
    }

    companion object {
        private const val AGENCY_DIR_ENV = "MT_STM_AGENCY_DIR"
    }
}
