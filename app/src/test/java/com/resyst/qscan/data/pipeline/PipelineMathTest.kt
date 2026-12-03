package com.resyst.qscan.data.pipeline

import com.resyst.qscan.data.local.db.MigrationSql
import com.resyst.qscan.data.local.storage.ProjectFileManager
import com.resyst.qscan.domain.model.RectBox
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PipelineMathTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun renumber_closesGapsAfterDelete() {
        val result = QuestionNumbering.renumberContiguously(listOf("a" to 1, "b" to 2, "d" to 4, "e" to 5))
        assertEquals(listOf("d" to 3, "e" to 4), result)
    }

    @Test
    fun renumber_contiguousInputYieldsNoChanges() {
        assertTrue(QuestionNumbering.renumberContiguously(listOf("a" to 1, "b" to 2)).isEmpty())
    }

    @Test
    fun renumber_ordersByCurrentNumberNotInputOrder() {
        val result = QuestionNumbering.renumberContiguously(listOf("c" to 9, "a" to 2, "b" to 5))
        assertEquals(listOf("a" to 1, "b" to 2, "c" to 3), result)
    }

    @Test
    fun verticalExtent_padsAndClamps() {
        val extent = BlockExtents.verticalExtent(
            listOf(RectBox(0, 100, 50, 150), RectBox(0, 400, 50, 450)),
            imageHeight = 1000
        )
        assertNotNull(extent)
        assertEquals(88, extent!!.first)
        assertEquals(462, extent.second)
    }

    @Test
    fun verticalExtent_clampsToImageBounds() {
        val extent = BlockExtents.verticalExtent(listOf(RectBox(0, 2, 10, 995)), imageHeight = 1000)
        assertEquals(0 to 1000, extent)
    }

    @Test
    fun verticalExtent_nullWithoutBoxes() {
        assertNull(BlockExtents.verticalExtent(emptyList(), 1000))
    }

    @Test
    fun matchBlocks_assignsEachSpatialBlockOnce() {
        val matches = BlockExtents.matchBlocks(listOf("", "q2", ""), listOf("", "q2", ""))
        assertEquals(listOf<Int?>(0, 1, 2), matches)
        assertEquals(listOf<Int?>(null), BlockExtents.matchBlocks(listOf("zzz"), listOf("a")))
    }

    @Test
    fun migration2to3_addsBlockIndexAndUserEditedWithDefaults() {
        assertEquals(2, MigrationSql.MIGRATION_2_3.size)
        assertTrue(MigrationSql.MIGRATION_2_3.all { it.startsWith("ALTER TABLE question_pages ADD COLUMN") })
        assertTrue(MigrationSql.MIGRATION_2_3[0].contains("blockIndex INTEGER NOT NULL DEFAULT 0"))
        assertTrue(MigrationSql.MIGRATION_2_3[1].contains("userEdited INTEGER NOT NULL DEFAULT 0"))
    }

    @Test
    fun prune_skipsProjectsWithBusyPages() {
        val manager = ProjectFileManager(tempFolder.root)
        listOf("p1", "p2", "p3").forEach { manager.createRawCaptureFile(it, "x").writeText("x") }
        val pruned = manager.pruneProjectsBeyondLimit(
            retainedProjectIdsNewestFirst = listOf("p1", "p2", "p3"),
            maxRetained = 1,
            skipProjectIds = setOf("p2")
        )
        assertEquals(listOf("p3"), pruned)
        assertTrue(manager.createRawCaptureFile("p2", "x").exists())
    }
}
