package com.resyst.qscan.data.pipeline

import android.util.Log
import androidx.room.withTransaction
import com.resyst.qscan.data.imaging.CropExpansion
import com.resyst.qscan.data.imaging.DiagramDetector
import com.resyst.qscan.data.imaging.ImageEnhancer
import com.resyst.qscan.data.imaging.ImageQualityAnalyzer
import com.resyst.qscan.data.imaging.QualityMetrics
import com.resyst.qscan.data.local.db.ProjectDao
import com.resyst.qscan.data.local.db.QScanDatabase
import com.resyst.qscan.data.local.db.QuestionPageDao
import com.resyst.qscan.data.local.db.QuestionPageEntity
import com.resyst.qscan.data.local.db.deserializeCropQuad
import com.resyst.qscan.data.local.db.deserializeOptions
import com.resyst.qscan.data.local.db.correctionsToSerializedString
import com.resyst.qscan.data.local.db.optionsToSerializedString
import com.resyst.qscan.data.local.db.serialize
import com.resyst.qscan.data.local.storage.ProjectFileManager
import com.resyst.qscan.data.ocr.LocalOcrEngine
import com.resyst.qscan.data.ocr.correction.OcrPostCorrector
import com.resyst.qscan.domain.classifier.ConfidenceClassifier
import com.resyst.qscan.domain.classifier.MoodlePageLayout
import com.resyst.qscan.domain.classifier.QuestionParser
import com.resyst.qscan.domain.model.CropQuad
import com.resyst.qscan.domain.model.OcrCorrection
import com.resyst.qscan.domain.model.OcrResult
import com.resyst.qscan.domain.model.ProcessingMode
import com.resyst.qscan.domain.model.QuestionType
import com.resyst.qscan.domain.model.RectBox
import com.resyst.qscan.domain.model.RelightFilter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Coordinates serialized background image enhancement, offline ML Kit OCR, diagram detection,
 * and confidence classification for captured question pages.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PageProcessingCoordinator(
    private val database: QScanDatabase,
    private val pageDao: QuestionPageDao,
    private val projectDao: ProjectDao,
    private val fileManager: ProjectFileManager,
    private val imageEnhancer: ImageEnhancer,
    private val imageQualityAnalyzer: ImageQualityAnalyzer,
    private val ocrEngine: LocalOcrEngine,
    private val diagramDetector: DiagramDetector,
    private val ocrCorrector: Lazy<OcrPostCorrector>? = null
) {
    private val layoutProbe = PageLayoutProbe(imageEnhancer, ocrEngine)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(2))
    private val channel = Channel<String>(Channel.UNLIMITED)
    private val jobOptions = ConcurrentHashMap<String, JobOptions>()

    /** Per-job behavior flags registered by [enqueue]. */
    private data class JobOptions(
        val allowMultiSplit: Boolean = true,
        val reprocess: Boolean = false,
        val updateSiblings: Boolean = false
    )

    /** Output of the image/OCR stage, before anything is committed to the database. */
    private class Imaging(
        val blocks: List<ConfidenceClassifier.ClassificationResult>,
        val diagramOwner: ConfidenceClassifier.ClassificationResult?,
        val diagramCropPath: String?,
        val blockCropPaths: List<String?>,
        /** Uncropped, oriented copy of the capture for blocks whose card crop looks incomplete. */
        val fullPhotoPath: String?,
        val enhancedFile: File,
        val sizeBytes: Long,
        val quality: QualityMetrics,
        val corrections: List<OcrCorrection>,
        /** Crop actually used (the text-anchored Moodle region when found, else the stored quad). */
        val effectiveQuad: CropQuad,
        /** Moodle "Question N" headers found on the photo, top to bottom. */
        val headers: List<MoodlePageLayout.Header>
    ) {
        /** The Moodle header that belongs to block [index] of this photo, if it can be matched. */
        fun headerFor(index: Int): MoodlePageLayout.Header? = when {
            headers.isEmpty() -> null
            blocks.size <= 1 -> if (index == 0) headers.first() else null
            headers.size == blocks.size -> headers[index]
            else -> headers.getOrNull(index)
        }

        fun createdPaths(): List<String> =
            listOfNotNull(enhancedFile.absolutePath, diagramCropPath, fullPhotoPath) + blockCropPaths.filterNotNull()
    }

    init {
        scope.launch {
            for (pageId in channel) {
                processPageSafe(pageId)
            }
        }
    }

    /**
     * Enqueues [pageId] for background enhancement and OCR classification.
     *
     * @param reprocess true when re-running OCR on an existing page (no duplicate detection).
     * @param updateSiblings when reprocessing, also update every page split from the same photo by block index.
     */
    fun enqueue(
        pageId: String,
        allowMultiSplit: Boolean = true,
        reprocess: Boolean = false,
        updateSiblings: Boolean = false
    ) {
        jobOptions[pageId] = JobOptions(allowMultiSplit, reprocess, updateSiblings)
        channel.trySend(pageId)
    }

    /** Re-enqueues any pages left in `PENDING` or `PROCESSING` state on application startup. */
    fun reprocessPendingOnLaunch() {
        scope.launch {
            try {
                pageDao.getPendingPages().forEach { page -> enqueue(page.id) }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to re-enqueue pending pages on launch", t)
            }
        }
    }

    /**
     * Waits until all `PENDING`/`PROCESSING` pages for [projectId] settle. Returns true when idle,
     * false when [timeoutMs] elapsed (or the pages could not be read) while work was still pending.
     */
    suspend fun awaitProjectIdle(projectId: String, timeoutMs: Long = 20_000L): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val pages = try {
                pageDao.getPagesSync(projectId)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (t: Throwable) {
                Log.e(TAG, "awaitProjectIdle: failed to read pages for $projectId", t)
                return false
            }
            val busy = pages.any {
                it.mode == ProcessingMode.PENDING.name || it.mode == ProcessingMode.PROCESSING.name
            }
            if (!busy) return true
            delay(250L)
        }
        return false
    }

    private suspend fun processPageSafe(pageId: String) {
        val opts = jobOptions.remove(pageId) ?: JobOptions()
        val initialEntity = try {
            pageDao.getById(pageId)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to load page $pageId", t)
            null
        } ?: return

        if (initialEntity.rawImagePath.isBlank()) {
            Log.w(TAG, "Page $pageId has no retained photo; marking FAILED")
            failPages(initialEntity.projectId, listOf(pageId), "Original photo is no longer available")
            return
        }

        try {
            pageDao.setModeAndReason(pageId, ProcessingMode.PROCESSING.name, "Processing image and running OCR")
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (t: Throwable) {
            Log.w(TAG, "Could not mark page $pageId as PROCESSING", t)
        }

        try {
            val imaging = runImaging(initialEntity, opts.reprocess)
            val candidates = try {
                commit(initialEntity, opts, imaging)
            } catch (t: Throwable) {
                // Commit rolled back: files written by this run are referenced by nothing.
                if (t !is CancellationException) {
                    runCatching { cleanupUnreferenced(initialEntity.projectId, imaging.createdPaths().toSet()) }
                        .onFailure { Log.w(TAG, "Cleanup after failed commit failed for $pageId", it) }
                }
                throw t
            }
            cleanupUnreferenced(initialEntity.projectId, candidates)
            projectDao.touchProject(initialEntity.projectId, System.currentTimeMillis())
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (t: Throwable) {
            Log.e(TAG, "Processing failed for page $pageId", t)
            val reason = t.message?.take(200) ?: "Processing failed"
            val ids = mutableListOf(pageId)
            if (opts.updateSiblings) {
                runCatching {
                    pageDao.getPagesSync(initialEntity.projectId)
                        .filter {
                            it.id != pageId && it.rawImagePath == initialEntity.rawImagePath &&
                                it.mode == ProcessingMode.PENDING.name
                        }
                        .forEach { ids += it.id }
                }.onFailure { Log.w(TAG, "Could not load siblings to fail for $pageId", it) }
            }
            failPages(initialEntity.projectId, ids, reason)
        }
    }

    private suspend fun failPages(projectId: String, ids: List<String>, reason: String) {
        for (id in ids) {
            try {
                pageDao.setModeAndReason(id, ProcessingMode.FAILED.name, reason)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (t: Throwable) {
                Log.e(TAG, "Could not mark page $id as FAILED", t)
            }
        }
        try {
            projectDao.touchProject(projectId, System.currentTimeMillis())
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (t: Throwable) {
            Log.w(TAG, "Could not touch project $projectId", t)
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Imaging stage
    // ---------------------------------------------------------------------------------------------

    private suspend fun runImaging(entity: QuestionPageEntity, reprocess: Boolean): Imaging {
        val pageId = entity.id
        val rawFile = File(entity.rawImagePath)
        if (!rawFile.exists()) {
            error("Raw capture file not found")
        }
        val storedQuad = deserializeCropQuad(entity.cropQuadSerialized)
        // Read the whole photo once for Moodle landmarks. On a first pass the text-anchored region
        // replaces the colour-based card crop; a re-run keeps the stored (possibly hand-edited) crop.
        val probe = layoutProbe.probe(rawFile)
        val cropQuad = if (!reprocess && probe.quad != null) probe.quad else storedQuad
        val filter = runCatching { RelightFilter.valueOf(entity.relightFilter) }
            .getOrDefault(RelightFilter.DOCUMENT_CRISP)
        val runTag = java.lang.Long.toString(System.currentTimeMillis(), 36)
        val enhancedFile = fileManager.createProcessedFile(entity.projectId, pageId, "enhanced_$runTag")
        val processed = imageEnhancer.processToBitmaps(rawFile = rawFile, cropQuad = cropQuad, filter = filter)

        val extraFiles = mutableListOf<String>()
        var success = false
        try {
            // OCR and diagram detection read the UNFILTERED bitmap; the filtered bitmap is stored.
            // Both share dimensions, so OCR/redaction/diagram boxes live in one coordinate space.
            val quality = imageQualityAnalyzer.analyze(processed.ocrBitmap)
            val rawOcr = ocrEngine.recognize(processed.ocrBitmap)
            val corrected = runCatching { ocrCorrector?.value?.correct(rawOcr) }
                .onFailure { Log.w(TAG, "OCR post-correction failed; using raw OCR", it) }
                .getOrNull()
            val ocrResult = corrected?.ocrResult ?: rawOcr
            val pageCorrections = corrected?.corrections.orEmpty()
            val chromeBoxes = ocrResult.lines
                .filter { QuestionParser.isAssessmentChromeForRedaction(it.text) }
                .map { it.box }
            val diagramBox = diagramDetector.detectInteriorDiagram(
                bitmap = processed.ocrBitmap,
                ocrBoxes = ocrResult.lines.map { it.box }
            )
            if (chromeBoxes.isNotEmpty()) {
                val neighbors = ocrResult.lines.map { it.box }.filter { it !in chromeBoxes }
                if (!imageEnhancer.redactInPlace(processed.bitmap, chromeBoxes, neighbors)) {
                    Log.w(TAG, "Chrome redaction skipped for page $pageId")
                }
            }
            // Single JPEG encode after redaction (no decode/re-encode generation loss).
            val finalSizeBytes = imageEnhancer.encodeToFile(processed.bitmap, enhancedFile, filter = filter)
            val classifiedBlocks = ConfidenceClassifier.classifyBlocks(
                ocrResult = ocrResult,
                imageWidth = processed.bitmap.width,
                diagramBox = diagramBox
            ).ifEmpty {
                listOf(ConfidenceClassifier.classify(ocrResult, diagramBox))
            }
            val primary = classifiedBlocks.first()
            Log.d(
                "QScanOCR",
                "Q#${entity.questionNumber} blocks=${classifiedBlocks.size} lines=${ocrResult.lines.size} diag=$diagramBox mode=${primary.mode} type=${primary.questionType} blur=${quality.isBlurry}(${quality.laplacianVariance.toInt()}) mean=${primary.meanConfidence} reason=${primary.reason}"
            )
            val diagramOwner = pickDiagramOwner(classifiedBlocks, ocrResult, processed.bitmap.width, diagramBox)
            var diagramCropPath: String? = null
            if (diagramOwner != null && diagramBox != null) {
                val diagFile = fileManager.createProcessedFile(entity.projectId, pageId, "diag_$runTag")
                extraFiles += diagFile.absolutePath
                diagramDetector.saveCroppedDiagram(processed.bitmap, diagramBox, diagFile)
                diagramCropPath = diagFile.absolutePath
            }
            val blockCropPaths = buildFallbackBlockCrops(entity, classifiedBlocks, ocrResult, processed.bitmap, extraFiles, runTag)
            val fullPhotoPath = if (classifiedBlocks.any { it.attachFullPhoto }) {
                saveFullPhoto(entity, rawFile, cropQuad, filter, runTag, extraFiles)
            } else {
                null
            }
            success = true
            return Imaging(
                blocks = classifiedBlocks,
                diagramOwner = diagramOwner,
                diagramCropPath = diagramCropPath,
                blockCropPaths = blockCropPaths,
                fullPhotoPath = fullPhotoPath,
                enhancedFile = enhancedFile,
                sizeBytes = finalSizeBytes,
                quality = quality,
                corrections = pageCorrections,
                effectiveQuad = cropQuad,
                headers = probe.headers
            )
        } finally {
            processed.recycle()
            if (!success) (extraFiles + enhancedFile.absolutePath).forEach { fileManager.deleteFileIfExists(it) }
        }
    }

    /** Saves a widened crop of the capture (see [CropExpansion]) for pages whose card crop looks incomplete. */
    private fun saveFullPhoto(
        entity: QuestionPageEntity,
        rawFile: File,
        cropQuad: CropQuad,
        filter: RelightFilter,
        runTag: String,
        createdFiles: MutableList<String>
    ): String? = try {
        val file = fileManager.createProcessedFile(entity.projectId, entity.id, "photo_$runTag")
        createdFiles += file.absolutePath
        imageEnhancer.processAndCompress(
            rawFile = rawFile,
            cropQuad = CropExpansion.expanded(cropQuad),
            filter = filter,
            outFile = file,
            maxBytes = FULL_PHOTO_MAX_BYTES
        ).recycle()
        file.absolutePath
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (t: Throwable) {
        Log.e(TAG, "Full-photo copy failed for page ${entity.id}; keeping the card crop", t)
        null
    }

    /**
     * For multi-block photos, saves a vertically-cropped image per IMAGE_FALLBACK block (extent of its OCR
     * line boxes plus padding) so each sibling page shows only its own question. Entries are null when
     * the block is not a fallback, the photo has one block, or the extent cannot be determined.
     */
    private fun buildFallbackBlockCrops(
        entity: QuestionPageEntity,
        blocks: List<ConfidenceClassifier.ClassificationResult>,
        ocrResult: OcrResult,
        bitmap: android.graphics.Bitmap,
        createdFiles: MutableList<String>,
        runTag: String
    ): List<String?> {
        if (blocks.size <= 1 || blocks.none { it.mode == ProcessingMode.IMAGE_FALLBACK }) {
            return List(blocks.size) { null }
        }
        val spatial = QuestionParser.extractSpatialBlocks(ocrResult.lines, bitmap.width)
        val matches = BlockExtents.matchBlocks(blocks.map { it.questionText }, spatial.map { it.parsed.questionText })
        return blocks.mapIndexed { idx, block ->
            if (block.mode != ProcessingMode.IMAGE_FALLBACK) return@mapIndexed null
            val spatialIdx = matches[idx]
            val extent = spatialIdx?.let { BlockExtents.verticalExtent(spatial[it].lines.map { l -> l.box }, bitmap.height) }
            if (extent == null) {
                Log.w(TAG, "No OCR extent for fallback block $idx of page ${entity.id}; using whole image")
                return@mapIndexed null
            }
            try {
                val file = fileManager.createProcessedFile(entity.projectId, entity.id, "blk${idx}_$runTag")
                createdFiles += file.absolutePath
                diagramDetector.saveCroppedDiagram(
                    bitmap = bitmap,
                    box = RectBox(0, extent.first, bitmap.width, extent.second),
                    outFile = file,
                    maxBytes = BLOCK_CROP_MAX_BYTES
                )
                file.absolutePath
            } catch (t: Exception) {
                Log.e(TAG, "Block crop failed for block $idx of page ${entity.id}; using whole image", t)
                null
            }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Commit stage (single transaction)
    // ---------------------------------------------------------------------------------------------

    /** Writes results atomically and returns file paths that may now be orphaned (checked by the caller). */
    private suspend fun commit(initial: QuestionPageEntity, opts: JobOptions, img: Imaging): Set<String> =
        database.withTransaction {
            val candidates = LinkedHashSet<String>(img.createdPaths())
            // Re-read inside the transaction so edits made while processing are not overwritten.
            val latest = pageDao.getById(initial.id)
            if (latest == null) {
                // Lead page was deleted mid-run: don't leave siblings queued with it stuck in PENDING.
                if (opts.updateSiblings) {
                    pageDao.getPagesSync(initial.projectId)
                        .filter { it.rawImagePath == initial.rawImagePath && it.mode == ProcessingMode.PENDING.name }
                        .forEach {
                            pageDao.setModeAndReason(it.id, ProcessingMode.FAILED.name, "Re-run interrupted; tap Retry failed")
                        }
                }
                return@withTransaction candidates
            }
            val siblings = pageDao.getPagesSync(latest.projectId)
                .filter { it.id != latest.id && it.rawImagePath == latest.rawImagePath }
            if (siblings.isNotEmpty()) {
                commitGroup(latest, siblings, opts, img, candidates)
            } else {
                commitSolo(latest, opts, img, candidates)
            }
            candidates
        }

    /** Reprocess of a page that shares its photo with sibling pages: each page takes blocks[blockIndex]. */
    private suspend fun commitGroup(
        latest: QuestionPageEntity,
        siblings: List<QuestionPageEntity>,
        opts: JobOptions,
        img: Imaging,
        candidates: MutableSet<String>
    ) {
        val targets = if (opts.updateSiblings) listOf(latest) + siblings else listOf(latest)
        for (target in targets) {
            candidates += pathsOf(target)
            val block = img.blocks.getOrNull(target.blockIndex)
            if (block == null) {
                val reason = "Re-run found ${img.blocks.size} question block(s); block #${target.blockIndex + 1} is no longer detected"
                Log.w(TAG, "${target.id}: $reason")
                pageDao.setModeAndReason(target.id, ProcessingMode.FAILED.name, reason)
                continue
            }
            pageDao.upsert(applyBlock(target, block, target.blockIndex, img))
        }
    }

    /** Initial processing or reprocess of a page that is alone for its photo (dedup/split allowed on initial). */
    private suspend fun commitSolo(
        latest: QuestionPageEntity,
        opts: JobOptions,
        img: Imaging,
        candidates: MutableSet<String>
    ) {
        val noOverride = latest.userOverrideMode == null
        val canSplit = opts.allowMultiSplit && !opts.reprocess && noOverride && latest.blockIndex == 0
        val doDedup = canSplit && !opts.reprocess

        val candidateBlocks: List<IndexedValue<ConfidenceClassifier.ClassificationResult>> = when {
            latest.blockIndex > 0 ->
                listOfNotNull(img.blocks.getOrNull(latest.blockIndex)?.let { IndexedValue(latest.blockIndex, it) })
            canSplit -> img.blocks.withIndex().toList()
            else -> listOf(IndexedValue(0, img.blocks.first()))
        }
        if (candidateBlocks.isEmpty()) {
            val reason = "Re-run found ${img.blocks.size} question block(s); block #${latest.blockIndex + 1} is no longer detected"
            Log.w(TAG, "${latest.id}: $reason")
            pageDao.setModeAndReason(latest.id, ProcessingMode.FAILED.name, reason)
            return
        }

        val kept = if (doDedup) dedupAgainstProject(latest, candidateBlocks, img, candidates) else candidateBlocks

        if (kept.isEmpty()) {
            Log.i(TAG, "All blocks of page ${latest.id} duplicate existing questions; discarding capture")
            candidates += pathsOf(latest)
            pageDao.deleteById(latest.id)
            renumberProject(latest.projectId)
            return
        }

        val primary = kept.first()
        pageDao.upsert(applyBlock(latest, primary.value, primary.index, img))

        if (kept.size > 1) {
            val shift = kept.size - 1
            pageDao.shiftQuestionNumbers(latest.projectId, latest.questionNumber, shift)
            val hash = effectiveHash(latest, img)
            for ((offset, indexed) in kept.drop(1).withIndex()) {
                val idx = offset + 1
                val (enhancedPath, diagPath) = blockPaths(indexed.index, indexed.value, img)
                val block = indexed.value
                pageDao.upsert(
                    QuestionPageEntity(
                        id = UUID.randomUUID().toString(),
                        projectId = latest.projectId,
                        questionNumber = latest.questionNumber + idx,
                        rawImagePath = latest.rawImagePath,
                        enhancedImagePath = enhancedPath,
                        diagramCropPath = diagPath,
                        cropQuadSerialized = img.effectiveQuad.serialize(),
                        relightFilter = latest.relightFilter,
                        mode = block.mode.name,
                        extractedQuestion = block.questionText,
                        extractedOptionsSerialized = optionsToSerializedString(block.options),
                        meanConfidence = block.meanConfidence,
                        minConfidence = block.minConfidence,
                        decisionReason = block.reason,
                        compressedSizeBytes = img.sizeBytes,
                        userOverrideMode = null,
                        createdAtMs = latest.createdAtMs + idx,
                        questionType = block.questionType.name,
                        dropdownOptionsSerialized = "",
                        isBlurry = img.quality.isBlurry,
                        blurScore = img.quality.laplacianVariance,
                        perceptualHash = hash,
                        blockIndex = indexed.index,
                        userEdited = false,
                        correctionsSerialized = correctionsToSerializedString(blockCorrections(block, img.corrections)),
                        sourceQuestionNumber = img.headerFor(indexed.index)?.number,
                        sourceMarks = img.headerFor(indexed.index)?.marks.orEmpty()
                    )
                )
            }
        }
    }

    /**
     * Drops blocks that duplicate a question on another photo. When the existing duplicate is only an
     * image fallback/failed and the new block is structured, the existing page is upgraded in place.
     */
    private suspend fun dedupAgainstProject(
        latest: QuestionPageEntity,
        blocks: List<IndexedValue<ConfidenceClassifier.ClassificationResult>>,
        img: Imaging,
        candidates: MutableSet<String>
    ): List<IndexedValue<ConfidenceClassifier.ClassificationResult>> {
        val existingOtherPages = pageDao.getPagesSync(latest.projectId).filter {
            it.id != latest.id && it.rawImagePath != latest.rawImagePath
        }
        return blocks.filter { indexed ->
            val block = indexed.value
            val number = img.headerFor(indexed.index)?.number
            val match = existingOtherPages.firstOrNull { existing ->
                val other = existing.sourceQuestionNumber
                if (number != null && other != null) {
                    // Moodle numbers decide: the same question asked twice in one quiz is two entries.
                    number == other
                } else {
                    ConfidenceClassifier.areDuplicateQuestions(
                        stemA = block.questionText,
                        optionsA = block.options,
                        stemB = existing.extractedQuestion,
                        optionsB = deserializeOptions(existing.extractedOptionsSerialized)
                    )
                }
            } ?: return@filter true

            val existingStructured = match.mode == ProcessingMode.TEXT_EXTRACTED.name ||
                match.mode == ProcessingMode.HYBRID_DIAGRAM.name
            val blockStructured = block.mode == ProcessingMode.TEXT_EXTRACTED ||
                block.mode == ProcessingMode.HYBRID_DIAGRAM
            if (!existingStructured && blockStructured && match.userOverrideMode == null && !match.userEdited) {
                val (enhancedPath, diagPath) = blockPaths(indexed.index, block, img)
                candidates += pathsOf(match)
                pageDao.upsert(
                    match.copy(
                        rawImagePath = latest.rawImagePath,
                        enhancedImagePath = enhancedPath,
                        diagramCropPath = diagPath,
                        cropQuadSerialized = img.effectiveQuad.serialize(),
                        relightFilter = latest.relightFilter,
                        mode = block.mode.name,
                        questionType = block.questionType.name,
                        extractedQuestion = block.questionText,
                        extractedOptionsSerialized = optionsToSerializedString(block.options),
                        meanConfidence = block.meanConfidence,
                        minConfidence = block.minConfidence,
                        decisionReason = block.reason,
                        compressedSizeBytes = img.sizeBytes,
                        isBlurry = img.quality.isBlurry,
                        blurScore = img.quality.laplacianVariance,
                        perceptualHash = effectiveHash(latest, img),
                        blockIndex = indexed.index,
                        correctionsSerialized = correctionsToSerializedString(blockCorrections(block, img.corrections)),
                        sourceQuestionNumber = img.headerFor(indexed.index)?.number ?: match.sourceQuestionNumber,
                        sourceMarks = img.headerFor(indexed.index)?.marks ?: match.sourceMarks
                    )
                )
            } else {
                Log.i(TAG, "Block ${indexed.index} of ${latest.id} duplicates page ${match.id}; skipping")
            }
            false
        }
    }

    /** Builds the updated entity for [target] from [block], preserving user-edited text and capture-time hash. */
    private fun applyBlock(
        target: QuestionPageEntity,
        block: ConfidenceClassifier.ClassificationResult,
        blockIndex: Int,
        img: Imaging
    ): QuestionPageEntity {
        val (enhancedPath, diagPath) = blockPaths(blockIndex, block, img)
        val keepUserText = target.userEdited
        val keepDropdownType = target.dropdownOptionsSerialized.isNotEmpty()
        return target.copy(
            enhancedImagePath = enhancedPath,
            diagramCropPath = diagPath,
            mode = block.mode.name,
            questionType = when {
                keepUserText -> target.questionType
                keepDropdownType -> QuestionType.MATCHING_DROPDOWN.name
                else -> block.questionType.name
            },
            extractedQuestion = if (keepUserText) target.extractedQuestion else block.questionText,
            extractedOptionsSerialized = if (keepUserText) {
                target.extractedOptionsSerialized
            } else {
                optionsToSerializedString(block.options)
            },
            meanConfidence = block.meanConfidence,
            minConfidence = block.minConfidence,
            decisionReason = block.reason,
            compressedSizeBytes = img.sizeBytes,
            isBlurry = img.quality.isBlurry,
            blurScore = img.quality.laplacianVariance,
            perceptualHash = effectiveHash(target, img),
            blockIndex = blockIndex,
            correctionsSerialized = if (keepUserText) {
                target.correctionsSerialized
            } else {
                correctionsToSerializedString(blockCorrections(block, img.corrections))
            },
            cropQuadSerialized = img.effectiveQuad.serialize(),
            sourceQuestionNumber = img.headerFor(blockIndex)?.number ?: target.sourceQuestionNumber,
            sourceMarks = img.headerFor(blockIndex)?.marks ?: target.sourceMarks
        )
    }

    /** Filters page-level [corrections] to words that actually appear in this [block]'s text. */
    private fun blockCorrections(
        block: ConfidenceClassifier.ClassificationResult,
        corrections: List<OcrCorrection>
    ): List<OcrCorrection> {
        if (corrections.isEmpty()) return emptyList()
        val combined = buildString {
            append(block.questionText)
            for (opt in block.options) {
                append(' ').append(opt)
            }
        }.lowercase()
        val tokens = WORD_BOUNDARY_REGEX.findAll(combined).map { it.value }.toHashSet()
        return corrections.filter { it.corrected.lowercase() in tokens }
    }

    /** Capture-time hash wins; the pipeline hash only fills a missing (0) one. */
    private fun effectiveHash(page: QuestionPageEntity, img: Imaging): Long =
        if (page.perceptualHash != 0L) page.perceptualHash else img.quality.dHash

    private fun blockPaths(
        index: Int,
        block: ConfidenceClassifier.ClassificationResult,
        img: Imaging
    ): Pair<String, String?> {
        val cropOrPage = img.blockCropPaths.getOrNull(index) ?: img.enhancedFile.absolutePath
        val fullPhoto = img.fullPhotoPath?.takeIf { block.attachFullPhoto }
        // An image-only page shows its "enhanced" image, so the full photo replaces the crop there.
        val enhanced = if (fullPhoto != null && block.mode == ProcessingMode.IMAGE_FALLBACK) fullPhoto else cropOrPage
        val diag = when {
            fullPhoto != null && block.mode == ProcessingMode.HYBRID_DIAGRAM -> fullPhoto
            block === img.diagramOwner && img.diagramCropPath != null -> img.diagramCropPath
            // No diagram crop, but the text has unreadable symbols or merged options: attach the card photo.
            block.attachFullImage && block.mode == ProcessingMode.HYBRID_DIAGRAM -> cropOrPage
            else -> null
        }
        return enhanced to diag
    }

    private fun pathsOf(page: QuestionPageEntity): List<String> = listOfNotNull(
        page.rawImagePath.takeIf { it.isNotBlank() },
        page.enhancedImagePath?.takeIf { it.isNotBlank() },
        page.diagramCropPath?.takeIf { it.isNotBlank() }
    )

    private suspend fun renumberProject(projectId: String) {
        val changes = QuestionNumbering.renumberContiguously(
            pageDao.getPagesSync(projectId).map { it.id to it.questionNumber }
        )
        for ((id, number) in changes) pageDao.updateQuestionNumber(id, number)
    }

    /** Deletes [candidates] that no page in the project references any more. */
    private suspend fun cleanupUnreferenced(projectId: String, candidates: Set<String>) {
        if (candidates.isEmpty()) return
        val referenced = pageDao.getPagesSync(projectId).flatMap { pathsOf(it) }.toSet()
        candidates.filter { it.isNotBlank() && it !in referenced }.forEach { path ->
            Log.d(TAG, "Deleting orphaned file $path")
            fileManager.deleteFileIfExists(path)
        }
    }

    /**
     * Chooses the single classified block that owns the page-level diagram: the HYBRID_DIAGRAM block
     * whose OCR line vertical extent overlaps the diagram box the most.
     */
    private fun pickDiagramOwner(
        classified: List<ConfidenceClassifier.ClassificationResult>,
        ocrResult: OcrResult,
        imageWidth: Int,
        diagramBox: RectBox?
    ): ConfidenceClassifier.ClassificationResult? {
        if (diagramBox == null) return null
        val hybrid = classified.filter { it.mode == ProcessingMode.HYBRID_DIAGRAM }
        if (hybrid.size <= 1) return hybrid.firstOrNull()
        val spatial = QuestionParser.extractSpatialBlocks(ocrResult.lines, imageWidth)
        val idx = diagramDetector.ownerBlockIndex(spatial.map { block -> block.lines.map { it.box } }, diagramBox)
        val ownerStem = spatial.getOrNull(idx)?.parsed?.questionText
        return hybrid.firstOrNull { it.questionText == ownerStem } ?: hybrid.first()
    }

    private companion object {
        const val TAG = "QScanPipeline"
        const val BLOCK_CROP_MAX_BYTES = 350_000L
        const val FULL_PHOTO_MAX_BYTES = 450_000L
        val WORD_BOUNDARY_REGEX = Regex("""[a-z0-9]+""")
    }
}
