package com.resyst.qscan.data.local.storage

import android.content.Context
import java.io.File

/** Manages internal file storage and photo retention pruning for scan projects and PDFs. */
class ProjectFileManager(private val baseDir: File) {

    constructor(context: Context) : this(context.filesDir)

    /** Returns the target file path for a raw camera capture under `projects/<projectId>/raw/`. */
    fun createRawCaptureFile(projectId: String, pageId: String): File =
        File(baseDir, "projects/$projectId/raw/$pageId.jpg").ensureParentDir()

    /** Returns the target file path for a processed or cropped image under `projects/<projectId>/processed/`. */
    fun createProcessedFile(projectId: String, pageId: String, suffix: String): File =
        File(baseDir, "projects/$projectId/processed/${pageId}_$suffix.jpg").ensureParentDir()

    /** Returns the target file path for an internally stored PDF under `pdfs/`. */
    fun createInternalPdfFile(fileName: String): File =
        File(baseDir, "pdfs/$fileName").ensureParentDir()

    /** Recursively deletes all retained photo directories for [projectId]. */
    fun deleteProjectPhotos(projectId: String) {
        val projectDir = File(baseDir, "projects/$projectId")
        if (projectDir.exists()) {
            projectDir.deleteRecursively()
        }
    }

    /** Deletes the file at [path] if it exists on disk. */
    fun deleteFileIfExists(path: String?) {
        if (path.isNullOrBlank()) return
        val file = File(path)
        if (file.exists()) {
            file.delete()
        }
    }

    /**
     * Deletes photo directories for all project IDs beyond the newest [maxRetained] entries
     * and returns the list of pruned project IDs. Projects in [skipProjectIds]
     * (e.g. with pending or processing pages) are never pruned.
     */
    fun pruneProjectsBeyondLimit(
        retainedProjectIdsNewestFirst: List<String>,
        maxRetained: Int = 5,
        skipProjectIds: Set<String> = emptySet()
    ): List<String> {
        val limit = maxRetained.coerceAtLeast(0)
        val toPrune = retainedProjectIdsNewestFirst.drop(limit).filter { it !in skipProjectIds }
        toPrune.forEach { projectId -> deleteProjectPhotos(projectId) }
        return toPrune
    }

    private fun File.ensureParentDir(): File {
        parentFile?.mkdirs()
        return this
    }
}
