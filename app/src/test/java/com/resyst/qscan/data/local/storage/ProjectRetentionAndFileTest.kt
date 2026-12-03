package com.resyst.qscan.data.local.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ProjectRetentionAndFileTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun createFiles_createsExpectedDirectoryHierarchy() {
        val manager = ProjectFileManager(tempFolder.root)

        val rawFile = manager.createRawCaptureFile(projectId = "proj-1", pageId = "page-1")
        val processedFile = manager.createProcessedFile(projectId = "proj-1", pageId = "page-1", suffix = "enh")
        val pdfFile = manager.createInternalPdfFile("Sample_123.pdf")

        assertTrue(rawFile.parentFile?.exists() == true)
        assertEquals(
            File(tempFolder.root, "projects/proj-1/raw/page-1.jpg").absolutePath,
            rawFile.absolutePath
        )
        assertTrue(processedFile.parentFile?.exists() == true)
        assertEquals(
            File(tempFolder.root, "projects/proj-1/processed/page-1_enh.jpg").absolutePath,
            processedFile.absolutePath
        )
        assertTrue(pdfFile.parentFile?.exists() == true)
        assertEquals(
            File(tempFolder.root, "pdfs/Sample_123.pdf").absolutePath,
            pdfFile.absolutePath
        )
    }

    @Test
    fun pruneProjectsBeyondLimit_keepsNewestFiveAndDeletesOlderDirectories() {
        val manager = ProjectFileManager(tempFolder.root)
        val projectIdsNewestFirst = (1..7).map { "proj-$it" }

        projectIdsNewestFirst.forEach { projectId ->
            val raw = manager.createRawCaptureFile(projectId, "page-1")
            raw.writeText("raw-$projectId")
            val processed = manager.createProcessedFile(projectId, "page-1", "enh")
            processed.writeText("enh-$projectId")
        }

        val pruned = manager.pruneProjectsBeyondLimit(projectIdsNewestFirst, maxRetained = 5)

        assertEquals(listOf("proj-6", "proj-7"), pruned)
        (1..5).forEach { idx ->
            val dir = File(tempFolder.root, "projects/proj-$idx")
            assertTrue("Expected proj-$idx directory to remain", dir.exists())
        }
        (6..7).forEach { idx ->
            val dir = File(tempFolder.root, "projects/proj-$idx")
            assertFalse("Expected proj-$idx directory to be deleted", dir.exists())
        }
    }

    @Test
    fun deleteFileIfExists_removesExistingFileAndIgnoresMissingOrNull() {
        val manager = ProjectFileManager(tempFolder.root)
        val file = manager.createRawCaptureFile("proj-x", "page-x").apply { writeText("bytes") }
        assertTrue(file.exists())

        manager.deleteFileIfExists(file.absolutePath)
        assertFalse(file.exists())

        manager.deleteFileIfExists(null)
        manager.deleteFileIfExists("")
        manager.deleteFileIfExists(File(tempFolder.root, "does/not/exist.jpg").absolutePath)
    }
}
