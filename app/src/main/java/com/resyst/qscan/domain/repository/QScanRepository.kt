package com.resyst.qscan.domain.repository

import com.resyst.qscan.domain.model.CropQuad
import com.resyst.qscan.domain.model.GeneratedPdf
import com.resyst.qscan.domain.model.ProcessingMode
import com.resyst.qscan.domain.model.Project
import com.resyst.qscan.domain.model.QuestionPage
import com.resyst.qscan.domain.model.RelightFilter
import kotlinx.coroutines.flow.Flow

/** Contract for managing scan projects, question pages, theme preferences, and PDF exports. */
interface QScanRepository {

    /** Emits all projects ordered by recency. */
    fun observeProjects(): Flow<List<Project>>

    /** Emits updates for a single project or null if deleted. */
    fun observeProject(projectId: String): Flow<Project?>

    /** Emits ordered question pages belonging to [projectId]. */
    fun observePages(projectId: String): Flow<List<QuestionPage>>

    /** Emits all generated PDF records. */
    fun observeGeneratedPdfs(): Flow<List<GeneratedPdf>>

    /** Emits the persisted dark theme preference. */
    fun observeIsDarkTheme(): Flow<Boolean>

    /** Persists the user's dark theme preference. */
    suspend fun setDarkTheme(isDark: Boolean)

    /** Emits whether auto-capture on alignment lock is enabled. */
    fun observeAutoCaptureEnabled(): Flow<Boolean>

    /** Persists whether auto-capture on alignment lock is enabled. */
    suspend fun setAutoCaptureEnabled(enabled: Boolean)

    /** Emits whether post-capture blur guard warnings are enabled. */
    fun observeBlurGuardEnabled(): Flow<Boolean>

    /** Persists whether post-capture blur guard warnings are enabled. */
    suspend fun setBlurGuardEnabled(enabled: Boolean)

    /** Emits whether near-duplicate capture warnings are enabled. */
    fun observeDedupGuardEnabled(): Flow<Boolean>

    /** Persists whether near-duplicate capture warnings are enabled. */
    suspend fun setDedupGuardEnabled(enabled: Boolean)

    /** Creates and persists a new scan project with the given [name]. */
    suspend fun createProject(name: String): Project

    /** Enqueues a captured page for OCR/relight processing, optionally replacing an existing page. */
    suspend fun enqueueCapturedPage(
        projectId: String,
        rawImagePath: String,
        cropQuad: CropQuad,
        filter: RelightFilter,
        replacePageId: String? = null,
        perceptualHash: Long? = null
    ): QuestionPage

    /** Updates a page's edited question text, options, and optional mode override. */
    suspend fun updatePageTextAndMode(
        pageId: String,
        questionText: String,
        options: List<String>,
        overrideMode: ProcessingMode?
    )

    /** Deletes a question page and associated local assets. */
    suspend fun deletePage(pageId: String)

    /** Deletes a project, all its question pages, and its working photo assets. */
    suspend fun deleteProject(projectId: String)

    /**
     * Enhances and runs offline OCR on a temporary dropdown screenshot at [rawDropdownImagePath],
     * parses dropdown choices, attaches them to [pageId], and deletes the temporary photo.
     */
    suspend fun attachDropdownOptions(pageId: String, rawDropdownImagePath: String): Result<List<String>>

    /** Re-runs image enhancement and offline OCR for [pageId]. */
    suspend fun reprocessPage(pageId: String)

    /** Re-runs image enhancement and offline OCR for all retained pages in [projectId]. */
    suspend fun reprocessProjectPages(projectId: String)

    /** Re-runs OCR for every FAILED page in [projectId] that still has its photo. */
    suspend fun reprocessFailedPages(projectId: String)

    /** Compiles all pages in [projectId] into a single PDF document. */
    suspend fun generatePdfForProject(projectId: String): Result<GeneratedPdf>

    /** Deletes a generated PDF record and its backing files. */
    suspend fun deleteGeneratedPdf(pdfId: String)

    /** Prunes retained photo assets beyond the newest [maxProjectsWithPhotos] projects. */
    suspend fun enforceProjectPhotoRetention(maxProjectsWithPhotos: Int = 5)
}
