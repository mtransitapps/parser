package org.mtransit.parser.mt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import java.nio.file.Files

class MReaderTest {

    @Test
    fun `findGeneratedFile reads new data mirror without generation prefix`() {
        val root = Files.createTempDirectory("m-reader").toFile()
        try {
            val expected = File(root, "data/current/gtfs_strings").apply {
                parentFile.mkdirs()
                writeText("1,'A'\n")
            }

            assertEquals(expected, findGeneratedFile(root, "current_", MGenerator.GTFS_STRINGS))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `findGeneratedFile preserves Android raw fallback`() {
        val root = Files.createTempDirectory("m-reader").toFile()
        try {
            val expected = File(
                root,
                "app-android/src/main/res-current/raw/current_gtfs_strings",
            ).apply {
                parentFile.mkdirs()
                writeText("1,'A'\n")
            }

            assertEquals(expected, findGeneratedFile(root, "current_", MGenerator.GTFS_STRINGS))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `findGeneratedFile prefers new mirror over stale Android raw`() {
        val root = Files.createTempDirectory("m-reader").toFile()
        try {
            val expected = File(root, "data/current/gtfs_strings").apply {
                parentFile.mkdirs()
                writeText("1,'A'\n")
            }
            File(root, "app-android/src/main/res-current/raw/current_gtfs_strings").apply {
                parentFile.mkdirs()
                writeText("2,'B'\n")
            }

            assertEquals(expected, findGeneratedFile(root, "current_", MGenerator.GTFS_STRINGS))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `findGeneratedFile falls back from next to current mirror`() {
        val root = Files.createTempDirectory("m-reader").toFile()
        try {
            val expected = File(root, "data/current/gtfs_schedule_path_ids").apply {
                parentFile.mkdirs()
                writeText("1,'TRIP-1'\n")
            }

            assertEquals(
                expected,
                findGeneratedFile(root, "next_", MGenerator.GTFS_SCHEDULE_TRIP_IDS),
            )
            assertNull(findGeneratedFile(root, "next_", MGenerator.GTFS_RDS_ROUTES))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `findGeneratedFile reads data mirror for empty fileBase`() {
        val root = Files.createTempDirectory("m-reader").toFile()
        try {
            val expected = File(root, "data/gtfs_strings").apply {
                parentFile.mkdirs()
                writeText("1,'A'\n")
            }

            assertEquals(expected, findGeneratedFile(root, "", MGenerator.GTFS_STRINGS))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `findGeneratedFile prefers data mirror over res raw for empty fileBase`() {
        val root = Files.createTempDirectory("m-reader").toFile()
        try {
            val expected = File(root, "data/gtfs_strings").apply {
                parentFile.mkdirs()
                writeText("1,'A'\n")
            }
            File(root, "app-android/src/main/res/raw/gtfs_strings").apply {
                parentFile.mkdirs()
                writeText("2,'B'\n")
            }

            assertEquals(expected, findGeneratedFile(root, "", MGenerator.GTFS_STRINGS))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `findGeneratedFile falls back from current to empty data mirror`() {
        val root = Files.createTempDirectory("m-reader").toFile()
        try {
            val expected = File(root, "data/gtfs_schedule_service_dates").apply {
                parentFile.mkdirs()
                writeText("'SVC',20261210,0,20261211,1\n")
            }

            assertEquals(
                expected,
                findGeneratedFile(root, "current_", MGenerator.GTFS_SCHEDULE_SERVICE_DATES),
            )
        } finally {
            root.deleteRecursively()
        }
    }
}
