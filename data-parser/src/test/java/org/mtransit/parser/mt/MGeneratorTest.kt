package org.mtransit.parser.mt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.mtransit.parser.mt.data.MSpec
import java.io.File
import java.nio.file.Files
import java.util.TreeMap

class MGeneratorTest {

    // https://developer.android.com/guide/topics/resources/string-resource#FormattingAndStyling
    // https://developer.android.com/guide/topics/resources/string-resource#escaping_quotes
    @Test
    fun test_escapeResString() {
        val string = "\\-@-?-'-\"-%"

        val result = MGenerator.escapeResString(string)

        assertEquals("\\\\-\\@-\\?-\\'-\\\"-%%", result)
    }

    @Test
    fun `syncStaticBundleOrClearLegacyMirror removes stale mirror when static generation is disabled`() {
        val root = Files.createTempDirectory("m-generator-mirror").toFile()
        try {
            val mainDir = File(root, "app-android/src/main")
            val rawDir = File(mainDir, "res-current/raw").apply { mkdirs() }
            val dataDir = File(root, "data/current").apply {
                mkdirs()
                resolve("keep.txt").writeText("keep")
            }
            File(mainDir, "res/values").apply {
                mkdirs()
                File(this, "gtfs_rts_values.xml").writeText(
                    """<resources><integer name="gtfs_rts_db_version">20261210</integer></resources>"""
                )
            }
            val emptySpec = MSpec(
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

            // 1. Static run moves raw files into data/current mirror
            rawDir.resolve("current_${MGenerator.GTFS_STRINGS}").writeText("1,'Old'\n")
            rawDir.resolve("current_${MGenerator.GTFS_SCHEDULE_TRIP_IDS}").writeText("10,'OLD-TRIP'\n")
            rawDir.resolve("current_${MGenerator.GTFS_SCHEDULE_SERVICE_DATES}").writeText("'OLD',20261210,0,20261211,1\n")

            MGenerator.syncStaticBundleOrClearLegacyMirror(rawDir, dataDir, "current_", emptySpec, true)

            assertEquals(File(dataDir, MGenerator.GTFS_STRINGS), findGeneratedFile(root, "current_", MGenerator.GTFS_STRINGS))
            assertFalse(rawDir.resolve("current_${MGenerator.GTFS_STRINGS}").exists())

            // 2. Subsequent legacy run writes fresh raw files and disables static generation
            val freshStrings = rawDir.resolve("current_${MGenerator.GTFS_STRINGS}").apply { writeText("1,'Fresh'\n") }
            val freshTripIds = rawDir.resolve("current_${MGenerator.GTFS_SCHEDULE_TRIP_IDS}").apply { writeText("10,'FRESH-TRIP'\n") }
            val freshServiceDates = rawDir.resolve("current_${MGenerator.GTFS_SCHEDULE_SERVICE_DATES}").apply {
                writeText("'FRESH',20261212,0,20261213,1\n")
            }

            MGenerator.syncStaticBundleOrClearLegacyMirror(rawDir, dataDir, "current_", emptySpec, false)

            assertEquals(freshStrings, findGeneratedFile(root, "current_", MGenerator.GTFS_STRINGS))
            assertEquals(freshTripIds, findGeneratedFile(root, "current_", MGenerator.GTFS_SCHEDULE_TRIP_IDS))
            assertEquals(freshServiceDates, findGeneratedFile(root, "current_", MGenerator.GTFS_SCHEDULE_SERVICE_DATES))
            assertEquals(setOf("keep.txt"), dataDir.listFiles().orEmpty().mapTo(mutableSetOf()) { it.name })
        } finally {
            root.deleteRecursively()
        }
    }
}
