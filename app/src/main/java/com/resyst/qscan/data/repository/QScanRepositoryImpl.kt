package com.resyst.qscan.data.repository

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.room.withTransaction
import com.resyst.qscan.data.local.db.QScanDatabase
import com.resyst.qscan.data.pipeline.QuestionNumbering
import com.resyst.qscan.data.imaging.ImageEnhancer
import com.resyst.qscan.data.local.db.GeneratedPdfDao
import com.resyst.qscan.data.local.db.ProjectDao
import com.resyst.qscan.data.local.db.ProjectEntity
import com.resyst.qscan.data.local.db.QuestionPageDao
import com.resyst.qscan.data.local.db.QuestionPageEntity
import com.resyst.qscan.data.local.db.optionsToSerializedString
import com.resyst.qscan.data.local.db.toDomain
import com.resyst.qscan.data.local.db.toEntity
import com.resyst.qscan.data.local.prefs.ThemePreferences
import com.resyst.qscan.data.local.storage.DownloadsPdfExporter
import com.resyst.qscan.data.local.storage.ProjectFileManager
import com.resyst.qscan.data.ocr.LocalOcrEngine
import com.resyst.qscan.data.pdf.AiReadablePdfGenerator
import com.resyst.qscan.data.pipeline.PageProcessingCoordinator
import com.resyst.qscan.domain.classifier.QuestionParser
import com.resyst.qscan.domain.model.CropQuad
import com.resyst.qscan.domain.model.GeneratedPdf
import com.resyst.qscan.domain.model.ProcessingMode
import com.resyst.qscan.domain.model.Project
import com.resyst.qscan.domain.model.QuestionPage
import com.resyst.qscan.domain.model.QuestionType
import com.resyst.qscan.domain.model.RelightFilter
import com.resyst.qscan.domain.repository.QScanRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/** Concrete repository coordinating Room persistence, DataStore preferences, file retention, PDF export, and OCR pipeline dispatch. */
class QScanRepositoryImpl(
    private val context: Context,
    private val database: QScanDatabase,
    private val projectDao: ProjectDao,
    private val pageDao: QuestionPageDao,
    private val pdfDao: GeneratedPdfDao,
    private val themePreferences: ThemePreferences,
    private val fileManager: ProjectFileManager,
    private val downloadsExporter: DownloadsPdfExporter,
    private val pdfGenerator: AiReadablePdfGenerator,
    private val imageEnhancer: ImageEnhancer,
    private val ocrEngine: LocalOcrEngine,
    private val coordinator: PageProcessingCoordinator,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : QScanRepository {

    override fun observeProjects(): Flow<List<Project>> =
        projectDao.observeProjectsWithStats().map { list -> list.map { it.toDomain() } }

    override fun observeProject(projectId: String): Flow<Project?> =
        projectDao.observeProjectWithStats(projectId).map { it?.toDomain() }

    override fun observePages(projectId: String): Flow<List<QuestionPage>> =
        pageDao.observePages(projectId).map { list -> list.map { it.toDomain() } }

    override fun observeGeneratedPdfs(): Flow<List<GeneratedPdf>> =
        pdfDao.observeAll().map { list -> list.map { it.toDomain() } }

    override fun observeIsDarkTheme(): Flow<Boolean> = themePreferences.isDarkTheme

    override suspend fun setDarkTheme(isDark: Boolean) {
        themePreferences.setDarkTheme(isDark)
    }

    override fun observeAutoCaptureEnabled(): Flow<Boolean> = themePreferences.autoCaptureEnabled

    override suspend fun setAutoCaptureEnabled(enabled: Boolean) {
        themePreferences.setAutoCaptureEnabled(enabled)
    }

    override fun observeBlurGuardEnabled(): Flow<Boolean> = themePreferences.blurGuardEnabled

    override suspend fun setBlurGuardEnabled(enabled: Boolean) {
        themePreferences.setBlurGuardEnabled(enabled)
    }

    override fun observeDedupGuardEnabled(): Flow<Boolean> = themePreferences.dedupGuardEnabled

    override suspend fun setDedupGuardEnabled(enabled: Boolean) {
        themePreferences.setDedupGuardEnabled(enabled)
    }

    override suspend fun createProject(name: String): Project = withContext(ioDispatcher) {
        val now = System.currentTimeMillis()
        val trimmedName = name.trim().ifEmpty { "Scan Project" }
        val entity = ProjectEntity(
            id = UUID.randomUUID().toString(),
            name = trimmedName,
            createdAtMs = now,
            updatedAtMs = now,
            photosRetained = true
        )
        projectDao.upsert(entity)
        enforceProjectPhotoRetention(DEFAULT_RETENTION_LIMIT)
        entity.toDomain(pageCount = 0, processedCount = 0)
    }

    override suspend fun enqueueCapturedPage(
        projectId: String,
        rawImagePath: String,
        cropQuad: CropQuad,
        filter: RelightFilter,
        replacePageId: String?,
        perceptualHash: Long?
    ): QuestionPage = withContext(ioDispatcher) {
        val now = System.currentTimeMillis()
        val existing = replacePageId?.let { pageDao.getById(it) }
        val pageId = existing?.id ?: UUID.randomUUID().toString()
        val compressedSize = File(rawImagePath).takeIf { it.exists() }?.length() ?: 0L

        // The max-number read and the insert must be atomic so concurrent captures never share a number.
        val page = database.withTransaction {
            val questionNumber = existing?.questionNumber ?: (pageDao.getMaxQuestionNumber(projectId) + 1)
            val newPage = QuestionPage(
                id = pageId,
                projectId = projectId,
                questionNumber = questionNumber,
                rawImagePath = rawImagePath,
                enhancedImagePath = null,
                diagramCropPath = null,
                cropQuad = cropQuad,
                relightFilter = filter,
                mode = ProcessingMode.PENDING,
                extractedQuestion = "",
                extractedOptions = emptyList(),
                meanConfidence = 0f,
                minConfidence = 0f,
                decisionReason = "Queued for processing",
                compressedSizeBytes = compressedSize,
                userOverrideMode = null,
                createdAtMs = existing?.createdAtMs ?: now,
                perceptualHash = perceptualHash ?: 0L,
                blockIndex = 0,
                userEdited = false
            )
            pageDao.upsert(newPage.toEntity())
            newPage
        }
        // Clean the old files only after the replacement row is persisted.
        if (existing != null) {
            deleteUnreferencedPageFiles(
                target = existing,
                excludedPaths = setOf(rawImagePath)
            )
        }
        projectDao.touchProject(projectId, now)
        projectDao.setPhotosRetained(projectId, true)
        enforceProjectPhotoRetention(DEFAULT_RETENTION_LIMIT)
        coordinator.enqueue(pageId, allowMultiSplit = replacePageId == null)
        page
    }

    override suspend fun updatePageTextAndMode(
        pageId: String,
        questionText: String,
        options: List<String>,
        overrideMode: ProcessingMode?
    ) = withContext(ioDispatcher) {
        val existing = pageDao.getById(pageId) ?: return@withContext
        val textChanged = questionText.trim() != existing.extractedQuestion.trim() ||
            optionsToSerializedString(options) != existing.extractedOptionsSerialized
        val effectiveOverride = overrideMode ?: textEditOverride(existing, questionText, textChanged)
        val updated = existing.copy(
            extractedQuestion = questionText,
            extractedOptionsSerialized = optionsToSerializedString(options),
            userOverrideMode = effectiveOverride?.name,
            userEdited = true,
            correctionsSerialized = if (textChanged) "" else existing.correctionsSerialized
        )
        pageDao.upsert(updated)
        projectDao.touchProject(existing.projectId, System.currentTimeMillis())
    }

    override suspend fun deletePage(pageId: String) = withContext(ioDispatcher) {
        val existing = pageDao.getById(pageId) ?: return@withContext
        // Delete the row first so the file-reference check sees the post-delete state.
        database.withTransaction {
            pageDao.deleteById(pageId)
            renumberProjectPages(existing.projectId)
        }
        deleteUnreferencedPageFiles(existing)
        projectDao.touchProject(existing.projectId, System.currentTimeMillis())
    }

    private suspend fun renumberProjectPages(projectId: String) {
        val changes = QuestionNumbering.renumberContiguously(
            pageDao.getPagesSync(projectId).map { it.id to it.questionNumber }
        )
        for ((id, number) in changes) pageDao.updateQuestionNumber(id, number)
    }

    /**
     * Decides the override for a text edit when the caller chose none: non-blank text on an
     * image-only page (IMAGE_FALLBACK/FAILED/PENDING) becomes TEXT_EXTRACTED so the PDF uses it.
     * Blank text keeps whatever override already exists.
     */
    private fun textEditOverride(existing: QuestionPageEntity, newText: String, textChanged: Boolean): ProcessingMode? {
        val current = existing.userOverrideMode?.let { runCatching { ProcessingMode.valueOf(it) }.getOrNull() }
        if (newText.isBlank() || !textChanged) return current
        val effective = current?.name ?: existing.mode
        val imageOnly = effective == ProcessingMode.IMAGE_FALLBACK.name ||
            effective == ProcessingMode.FAILED.name ||
            effective == ProcessingMode.PENDING.name
        return if (imageOnly) ProcessingMode.TEXT_EXTRACTED else current
    }

    private suspend fun deleteUnreferencedPageFiles(
        target: QuestionPageEntity,
        excludedPaths: Set<String> = emptySet()
    ) {
        val otherPages = pageDao.getPagesSync(target.projectId).filter { it.id != target.id }
        val referencedPaths = buildSet {
            addAll(excludedPaths)
            for (other in otherPages) {
                if (other.rawImagePath.isNotBlank()) add(other.rawImagePath)
                other.enhancedImagePath?.takeIf { it.isNotBlank() }?.let(::add)
                other.diagramCropPath?.takeIf { it.isNotBlank() }?.let(::add)
            }
        }
        listOfNotNull(
            target.rawImagePath.takeIf { it.isNotBlank() },
            target.enhancedImagePath?.takeIf { it.isNotBlank() },
            target.diagramCropPath?.takeIf { it.isNotBlank() }
        ).distinct().forEach { path ->
            if (path !in referencedPaths) {
                fileManager.deleteFileIfExists(path)
            }
        }
    }

    override suspend fun deleteProject(projectId: String) = withContext(ioDispatcher) {
        val pages = pageDao.getPagesSync(projectId)
        pages.forEach { page ->
            fileManager.deleteFileIfExists(page.rawImagePath)
            fileManager.deleteFileIfExists(page.enhancedImagePath)
            fileManager.deleteFileIfExists(page.diagramCropPath)
        }
        fileManager.deleteProjectPhotos(projectId)
        projectDao.deleteById(projectId)
    }

    override suspend fun attachDropdownOptions(
        pageId: String,
        rawDropdownImagePath: String
    ): Result<List<String>> = withContext(ioDispatcher) {
        val tempRawFile = File(rawDropdownImagePath)
        try {
            val existing = pageDao.getById(pageId)
                ?: return@withContext Result.failure(IllegalArgumentException("Page not found: $pageId"))
            if (!tempRawFile.exists()) {
                return@withContext Result.failure(IllegalArgumentException("Dropdown image not found"))
            }

            // Full-frame quad (FULL is a 4%-96% inset), unfiltered OCR bitmap, no temp JPEG.
            val processed = imageEnhancer.processToBitmaps(
                rawFile = tempRawFile,
                cropQuad = FULL_FRAME_QUAD,
                filter = RelightFilter.ORIGINAL
            )
            val choices = try {
                val ocrResult = ocrEngine.recognize(processed.ocrBitmap)
                QuestionParser.parseDropdownChoices(ocrResult.lines.map { it.text })
            } finally {
                processed.recycle()
            }

            val latest = pageDao.getById(pageId) ?: existing
            pageDao.upsert(
                latest.copy(
                    dropdownOptionsSerialized = optionsToSerializedString(choices),
                    questionType = QuestionType.MATCHING_DROPDOWN.name
                )
            )
            projectDao.touchProject(latest.projectId, System.currentTimeMillis())
            Result.success(choices)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (t: Throwable) {
            Log.e(TAG, "Dropdown OCR failed for page $pageId", t)
            Result.failure(t)
        } finally {
            fileManager.deleteFileIfExists(rawDropdownImagePath)
        }
    }

    override suspend fun reprocessPage(pageId: String) = withContext(ioDispatcher) {
        val existing = pageDao.getById(pageId) ?: return@withContext
        if (existing.rawImagePath.isBlank()) {
            throw IllegalStateException("The original photo is no longer retained, so OCR cannot be re-run")
        }
        // Keep userOverrideMode; only the OCR text is replaced.
        pageDao.markPendingForReprocess(pageId, REPROCESS_REASON)
        coordinator.enqueue(pageId, reprocess = true)
    }

    override suspend fun reprocessProjectPages(projectId: String) = withContext(ioDispatcher) {
        val groups = pageDao.getPagesSync(projectId)
            .filter { it.rawImagePath.isNotBlank() }
            .groupBy { it.rawImagePath }
        if (groups.isEmpty()) {
            throw IllegalStateException("No original photos are retained, so OCR cannot be re-run")
        }
        // Each raw image is processed once; siblings from the same photo are updated by block index.
        for (group in groups.values) {
            group.forEach { pageDao.markPendingForReprocess(it.id, REPROCESS_REASON) }
            val lead = group.minByOrNull { it.blockIndex } ?: continue
            coordinator.enqueue(lead.id, reprocess = true, updateSiblings = true)
        }
    }

    override suspend fun reprocessFailedPages(projectId: String) = withContext(ioDispatcher) {
        val failed = pageDao.getPagesSync(projectId).filter {
            it.mode == ProcessingMode.FAILED.name && it.rawImagePath.isNotBlank()
        }
        for (page in failed) {
            pageDao.markPendingForReprocess(page.id, REPROCESS_REASON)
            coordinator.enqueue(page.id, reprocess = true)
        }
    }

    override suspend fun generatePdfForProject(projectId: String): Result<GeneratedPdf> =
        withContext(ioDispatcher) {
            val project = projectDao.getById(projectId)
                ?: return@withContext Result.failure(IllegalArgumentException("Project not found: $projectId"))
            if (pageDao.getPagesSync(projectId).isEmpty()) {
                return@withContext Result.failure(IllegalStateException("Project has no pages to export"))
            }
            if (!coordinator.awaitProjectIdle(projectId)) {
                val busy = pageDao.getPagesSync(projectId).count {
                    it.mode == ProcessingMode.PENDING.name || it.mode == ProcessingMode.PROCESSING.name
                }
                return@withContext Result.failure(
                    IllegalStateException("Still processing $busy pages — try again shortly")
                )
            }
            val pages = pageDao.getPagesSync(projectId).map { it.toDomain() }
            if (pages.isEmpty()) {
                return@withContext Result.failure(IllegalStateException("Project has no pages to export"))
            }

            val timestamp = System.currentTimeMillis()
            val safeName = sanitizeFileName(project.name)
            val fileName = "${safeName}_${timestamp}.pdf"
            val outFile = fileManager.createInternalPdfFile(fileName)

            val generationResult = pdfGenerator.generate(project.name, pages, outFile)
            val generatedFile = generationResult.getOrElse { error ->
                fileManager.deleteFileIfExists(outFile.absolutePath)
                return@withContext Result.failure(error)
            }

            val publicUri = runCatching {
                downloadsExporter.exportToDownloads(generatedFile, fileName)
            }.getOrElse { error ->
                Log.e(TAG, "Export to Downloads failed", error)
                fileManager.deleteFileIfExists(generatedFile.absolutePath)
                return@withContext Result.failure(error)
            }

            val record = GeneratedPdf(
                id = UUID.randomUUID().toString(),
                projectId = projectId,
                title = project.name,
                fileName = fileName,
                publicUriString = publicUri,
                internalPath = generatedFile.absolutePath,
                pageCount = pages.size,
                sizeBytes = generatedFile.length(),
                createdAtMs = timestamp
            )
            pdfDao.upsert(record.toEntity())
            Result.success(record)
        }

    override suspend fun deleteGeneratedPdf(pdfId: String) = withContext(ioDispatcher) {
        val existing = pdfDao.getById(pdfId) ?: return@withContext
        fileManager.deleteFileIfExists(existing.internalPath)
        deletePublicPdfQuietly(existing.publicUriString)
        pdfDao.deleteById(pdfId)
    }

    override suspend fun enforceProjectPhotoRetention(maxProjectsWithPhotos: Int) =
        withContext(ioDispatcher) {
            val retainedNewestFirst = projectDao.getRetainedPhotoProjects().map { it.id }
            // Never prune a project whose pages are still pending/processing (they need their photos).
            val busyProjectIds = pageDao.getProjectIdsWithBusyPages().toSet()
            val prunedIds = fileManager.pruneProjectsBeyondLimit(
                retainedProjectIdsNewestFirst = retainedNewestFirst,
                maxRetained = maxProjectsWithPhotos,
                skipProjectIds = busyProjectIds
            )
            prunedIds.forEach { projectId ->
                projectDao.setPhotosRetained(projectId, false)
                pageDao.clearImagePathsForProject(projectId)
            }
        }

    private fun deletePublicPdfQuietly(uriString: String) {
        if (uriString.isBlank()) return
        runCatching {
            val uri = Uri.parse(uriString)
            when (uri.scheme) {
                "content" -> context.contentResolver.delete(uri, null, null)
                "file" -> uri.path?.let { fileManager.deleteFileIfExists(it) }
            }
        }
    }

    private fun sanitizeFileName(rawName: String): String =
        rawName
            .replace(Regex("[^A-Za-z0-9._-]+"), "_")
            .trim('_')
            .ifEmpty { "QScan" }

    companion object {
        private const val TAG = "QScanRepo"
        private const val REPROCESS_REASON = "Queued for OCR re-processing"
        private val FULL_FRAME_QUAD = CropQuad(
            topLeft = com.resyst.qscan.domain.model.PointF2(0f, 0f),
            topRight = com.resyst.qscan.domain.model.PointF2(1f, 0f),
            bottomRight = com.resyst.qscan.domain.model.PointF2(1f, 1f),
            bottomLeft = com.resyst.qscan.domain.model.PointF2(0f, 1f)
        )
        private const val DEFAULT_RETENTION_LIMIT = 5
    }
}
