package com.resyst.qscan.ui.screens.capture

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.resyst.qscan.data.imaging.BurstPicker
import com.resyst.qscan.data.imaging.MoodleFrameAnalyzer
import com.resyst.qscan.data.imaging.DocumentCropDetector
import com.resyst.qscan.data.imaging.GalleryImporter
import com.resyst.qscan.data.imaging.ImageCompressor
import com.resyst.qscan.data.imaging.ImageOrigin
import com.resyst.qscan.data.imaging.ImageQualityAnalyzer
import com.resyst.qscan.data.imaging.ScreenshotHeuristics
import com.resyst.qscan.data.local.storage.ProjectFileManager
import com.resyst.qscan.domain.model.CropQuad
import com.resyst.qscan.domain.model.ProcessingMode
import com.resyst.qscan.domain.model.Project
import com.resyst.qscan.domain.model.QuestionPage
import com.resyst.qscan.domain.model.QuestionType
import com.resyst.qscan.domain.model.RelightFilter
import com.resyst.qscan.domain.repository.QScanRepository
import com.resyst.qscan.ui.components.GalleryImportRunner
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Ephemeral state for a freshly snapped photo (or just-captured page reopened for cropping)
 * awaiting user crop/filter confirmation.
 */
data class PendingCapture(
    val pageId: String,
    val rawFile: File,
    val previewBitmap: Bitmap,
    val cropQuad: CropQuad,
    val filter: RelightFilter = RelightFilter.DOCUMENT_CRISP,
    val dHash: Long = 0L,
    val isEditingSavedPage: Boolean = false,
    val questionNumberOverride: Int? = null
)

/** Pacing phase shown between auto-captured questions (`EDIT_WINDOW` -> `NEXT_COUNTDOWN` = 10s total). */
enum class CaptureBreakPhase {
    EDIT_WINDOW,
    NEXT_COUNTDOWN,
    SIMPLE_CONFIRM
}

/**
 * Confirmation & pacing banner displayed in the viewfinder after a capture or dropdown scan succeeds.
 */
data class CapturedBanner(
    val pageId: String,
    val title: String,
    val subtitle: String,
    val canUndo: Boolean = true,
    val questionNumber: Int = 1,
    val previewImagePath: String? = null,
    val cropQuad: CropQuad = CropQuad.NONE,
    val phase: CaptureBreakPhase = CaptureBreakPhase.SIMPLE_CONFIRM,
    val secondsRemaining: Int = 0
)

/**
 * ViewModel driving continuous rapid-fire CameraX question capture, live auto-capture OCR queue
 * dispatch, smart blur/duplicate guardrails, Moodle dropdown choice capture, and manual crop/relight.
 */
class CaptureViewModel(
    private val projectId: String,
    private val replacePageId: String?,
    private val dropdownForPageId: String? = null,
    private val repository: QScanRepository,
    private val fileManager: ProjectFileManager,
    private val cropDetector: DocumentCropDetector,
    private val qualityAnalyzer: ImageQualityAnalyzer,
    private val imageCompressor: ImageCompressor,
    galleryImporter: GalleryImporter
) : ViewModel() {

    private val importRunner = GalleryImportRunner(galleryImporter, viewModelScope)

    /** Progress / result state of the current gallery import. */
    val galleryImportState = importRunner.state

    /** Clears the import result banner. */
    fun dismissGalleryImport() = importRunner.dismiss()

    /**
     * Imports photos picked in the gallery in selection order. In retake mode ([replacePageId]
     * set) the single picked photo replaces that page and [onReplaceDone] is invoked.
     */
    fun importFromGallery(uris: List<Uri>, onReplaceDone: () -> Unit = {}) {
        if (_activeDropdownPageId.value != null || dropdownForPageId != null) return
        val replacing = replacePageId != null
        importRunner.start(
            projectId = projectId,
            uris = if (replacing) uris.take(1) else uris,
            replacePageId = replacePageId,
            dedupEnabled = !replacing && dedupGuardEnabled.value
        ) { summary ->
            if (replacing && summary.imported > 0) onReplaceDone()
        }
    }

    /** Compresses a camera shot in place; keeps the original when compression fails. */
    private suspend fun compressShotInPlace(rawFile: File) {
        withContext(Dispatchers.IO) {
            try {
                imageCompressor.compress(rawFile, rawFile)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.w(TAG, "Camera shot compression failed; keeping original", t)
            }
        }
    }

    val project: StateFlow<Project?> = repository.observeProject(projectId)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val pages: StateFlow<List<QuestionPage>> = repository.observePages(projectId)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val autoCaptureEnabled: StateFlow<Boolean> = repository.observeAutoCaptureEnabled()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)

    val blurGuardEnabled: StateFlow<Boolean> = repository.observeBlurGuardEnabled()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)

    val dedupGuardEnabled: StateFlow<Boolean> = repository.observeDedupGuardEnabled()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)

    private val sessionHashes = MutableStateFlow<List<Long>>(emptyList())
    private val sessionHashByPageId = ConcurrentHashMap<String, Long>()

    val knownHashes: StateFlow<List<Long>> = combine(pages, sessionHashes) { pageList, sessionList ->
        val dbHashes = pageList
            .asSequence()
            .filter { it.id != replacePageId }
            .map { it.perceptualHash }
            .filter { it != 0L }
            .toList()
        (dbHashes + sessionList).filter { it != 0L }.distinct()
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _pendingCapture = MutableStateFlow<PendingCapture?>(null)
    val pendingCapture: StateFlow<PendingCapture?> = _pendingCapture.asStateFlow()

    private val _isDecodingShot = MutableStateFlow(false)
    val isDecodingShot: StateFlow<Boolean> = _isDecodingShot.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    private val _blurOrDupWarning = MutableStateFlow<String?>(null)
    val blurOrDupWarning: StateFlow<String?> = _blurOrDupWarning.asStateFlow()

    private val _capturedBanner = MutableStateFlow<CapturedBanner?>(null)
    val capturedBanner: StateFlow<CapturedBanner?> = _capturedBanner.asStateFlow()

    private val _lastSubmittedPageId = MutableStateFlow<String?>(null)
    private val _dismissedDropdownPageIds = MutableStateFlow<Set<String>>(emptySet())

    private val _pendingDropdownPrompt = MutableStateFlow<QuestionPage?>(null)
    val pendingDropdownPrompt: StateFlow<QuestionPage?> = _pendingDropdownPrompt.asStateFlow()

    private val _activeDropdownPageId = MutableStateFlow<String?>(dropdownForPageId)
    val activeDropdownPageId: StateFlow<String?> = _activeDropdownPageId.asStateFlow()

    private var bannerAutoClearJob: Job? = null
    private var warningAutoClearJob: Job? = null

    init {
        viewModelScope.launch {
            combine(
                pages,
                _lastSubmittedPageId,
                _dismissedDropdownPageIds,
                _capturedBanner
            ) { pageList, lastId, dismissedIds, banner ->
                if (lastId == null ||
                    lastId in dismissedIds ||
                    _activeDropdownPageId.value != null ||
                    banner?.phase == CaptureBreakPhase.EDIT_WINDOW
                ) {
                    null
                } else {
                    pageList.firstOrNull { page ->
                        page.id == lastId &&
                            page.mode != ProcessingMode.PENDING &&
                            page.mode != ProcessingMode.PROCESSING &&
                            page.mode != ProcessingMode.FAILED &&
                            page.questionType == QuestionType.MATCHING_DROPDOWN &&
                            page.dropdownOptions.isEmpty()
                    }
                }
            }.collect { match ->
                _pendingDropdownPrompt.value = match
            }
        }
    }

    /** Toggles live auto-capture mode and persists the preference. */
    fun toggleAutoCapture() {
        val next = !autoCaptureEnabled.value
        viewModelScope.launch {
            repository.setAutoCaptureEnabled(next)
        }
    }

    /** Undoes the most recent auto-captured page by deleting it and cancelling any active break timer. */
    fun undoLastAutoCapture() {
        val banner = _capturedBanner.value ?: return
        if (!banner.canUndo) return
        bannerAutoClearJob?.cancel()
        _capturedBanner.value = null
        if (_lastSubmittedPageId.value == banner.pageId) {
            _lastSubmittedPageId.value = null
        }
        val removedHash = sessionHashByPageId.remove(banner.pageId)
        if (removedHash != null) {
            sessionHashes.update { list -> list.filterNot { it == removedHash } }
        }
        viewModelScope.launch {
            repository.deletePage(banner.pageId)
        }
    }

    /** Opens the Crop & Relight editor for the just-captured page during the 5-second touch window. */
    fun openCapturedForEdit() {
        val banner = _capturedBanner.value ?: return
        val imagePath = banner.previewImagePath ?: return
        val rawFile = File(imagePath)
        if (!rawFile.exists()) return
        bannerAutoClearJob?.cancel()
        _capturedBanner.value = null

        viewModelScope.launch {
            _isDecodingShot.value = true
            try {
                val (bitmap, resolvedQuad) = withContext(Dispatchers.Default) {
                    val decoded = decodePreviewBitmap(rawFile, MAX_PREVIEW_DIM)
                    val quad = if (ScreenshotHeuristics.isUndetected(banner.cropQuad)) {
                        cropDetector.detectQuad(decoded, ImageOrigin.CAMERA)
                    } else {
                        banner.cropQuad
                    }
                    decoded to quad
                }
                _pendingCapture.value = PendingCapture(
                    pageId = banner.pageId,
                    rawFile = rawFile,
                    previewBitmap = bitmap,
                    cropQuad = resolvedQuad,
                    filter = RelightFilter.DOCUMENT_CRISP,
                    dHash = sessionHashByPageId[banner.pageId] ?: 0L,
                    isEditingSavedPage = true,
                    questionNumberOverride = banner.questionNumber
                )
            } catch (t: Throwable) {
                Log.w(TAG, "Unable to open captured image for editing", t)
                _errorMessage.value = t.message ?: "Unable to open captured image for editing"
            } finally {
                _isDecodingShot.value = false
            }
        }
    }

    /** Cancels the remaining cooldown break so the camera can scan the next question right away. */
    fun skipCaptureBreak() {
        val banner = _capturedBanner.value ?: return
        if (banner.phase != CaptureBreakPhase.NEXT_COUNTDOWN) return
        bannerAutoClearJob?.cancel()
        _capturedBanner.value = null
    }

    /** Enters in-camera dropdown scan mode for [pageId] and dismisses the detection prompt. */
    fun acceptDropdownScan(pageId: String) {
        bannerAutoClearJob?.cancel()
        _capturedBanner.value = null
        _activeDropdownPageId.value = pageId
        _pendingDropdownPrompt.value = null
    }

    /** Dismisses the dropdown prompt or cancels active in-camera dropdown scanning for [pageId]. */
    fun dismissDropdownPrompt(pageId: String) {
        _dismissedDropdownPageIds.update { it + pageId }
        _pendingDropdownPrompt.value = null
        if (_activeDropdownPageId.value == pageId) {
            _activeDropdownPageId.value = null
        }
    }

    /**
     * Allocates a target raw capture file, using a temporary file key for dropdown captures
     * or a unique temp name during retake (so the existing page's raw file is never overwritten;
     * [replacePageId] stays the DB id only).
     */
    fun createTargetFileForShot(): Pair<String, File> {
        val effectiveDropdownId = _activeDropdownPageId.value ?: dropdownForPageId
        val pageId = when {
            effectiveDropdownId != null -> "dropdown_${effectiveDropdownId}_${UUID.randomUUID()}"
            replacePageId != null -> "${replacePageId}_r_${UUID.randomUUID()}"
            else -> UUID.randomUUID().toString()
        }
        val rawFile = fileManager.createRawCaptureFile(projectId, pageId)
        return pageId to rawFile
    }

    /**
     * Decodes a memory-safe downscaled EXIF-oriented preview bitmap, rejects blurry shots when
     * [blurGuardEnabled] is active, and detects initial document quad for manual [CropReviewSheet].
     */
    fun onPhotoCaptured(pageId: String, rawFile: File) {
        viewModelScope.launch {
            _isDecodingShot.value = true
            _errorMessage.value = null
            try {
                if (_activeDropdownPageId.value == null && dropdownForPageId == null) {
                    compressShotInPlace(rawFile)
                }
                val (previewBitmap, quad, metrics) = withContext(Dispatchers.Default) {
                    val bitmap = decodePreviewBitmap(rawFile, MAX_PREVIEW_DIM)
                    val detectedQuad = cropDetector.detectQuad(bitmap, ImageOrigin.CAMERA)
                    val quality = qualityAnalyzer.analyze(bitmap, detectedQuad)
                    Triple(bitmap, detectedQuad, quality)
                }
                if (blurGuardEnabled.value && metrics.isBlurry) {
                    withContext(Dispatchers.IO) {
                        fileManager.deleteFileIfExists(rawFile.absolutePath)
                    }
                    // Not shown anywhere yet, so safe to free immediately.
                    if (!previewBitmap.isRecycled) previewBitmap.recycle()
                    showWarning(BLUR_WARNING_MESSAGE)
                    return@launch
                }
                if (MoodleFrameAnalyzer.BLOCK_REPEATS_BY_PICTURE_HASH &&
                    replacePageId == null &&
                    _activeDropdownPageId.value == null &&
                    dropdownForPageId == null &&
                    dedupGuardEnabled.value &&
                    metrics.dHash != 0L &&
                    qualityAnalyzer.isNearDuplicate(metrics.dHash, knownHashes.value)
                ) {
                    // Manual shot: warn but still open the crop sheet so the user decides.
                    showWarning(DUPLICATE_WARNING_MESSAGE)
                }
                _pendingCapture.value = PendingCapture(
                    pageId = pageId,
                    rawFile = rawFile,
                    previewBitmap = previewBitmap,
                    cropQuad = quad,
                    filter = RelightFilter.DOCUMENT_CRISP,
                    dHash = metrics.dHash
                )
            } catch (t: Throwable) {
                Log.w(TAG, "Manual capture decode failed", t)
                fileManager.deleteFileIfExists(rawFile.absolutePath)
                _errorMessage.value = t.message ?: "Unable to read captured image"
            } finally {
                _isDecodingShot.value = false
            }
        }
    }

    /**
     * Processes an auto-captured shot (or dropdown capture when [activeDropdownPageId] or
     * [dropdownForPageId] is set), enforces blur and near-duplicate guards, enqueues OCR with
     * [RelightFilter.DOCUMENT_CRISP], and invokes [onReplaceOrExternalDropdownDone] on Main when
     * completing an external dropdown capture or page replacement.
     */
    fun onAutoPhotoCaptured(
        rawFile: File,
        fallbackQuad: CropQuad?,
        onReplaceOrExternalDropdownDone: () -> Unit
    ) {
        // Set synchronously so a second auto trigger cannot slip in before the coroutine starts.
        _isDecodingShot.value = true
        viewModelScope.launch(Dispatchers.Default) {
          try {
            _errorMessage.value = null
            val effectiveDropdownId = _activeDropdownPageId.value ?: dropdownForPageId
            if (effectiveDropdownId != null) {
                try {
                    val result = repository.attachDropdownOptions(
                        pageId = effectiveDropdownId,
                        rawDropdownImagePath = rawFile.absolutePath
                    )
                    result.fold(
                        onSuccess = {
                            if (dropdownForPageId != null) {
                                withContext(Dispatchers.Main) {
                                    onReplaceOrExternalDropdownDone()
                                }
                            } else {
                                _activeDropdownPageId.value = null
                                _dismissedDropdownPageIds.update { it + effectiveDropdownId }
                                withContext(Dispatchers.Main) {
                                    showCapturedBanner(
                                        CapturedBanner(
                                            pageId = effectiveDropdownId,
                                            title = "✓ Dropdown choices saved",
                                            subtitle = "Now move to next question",
                                            canUndo = false
                                        )
                                    )
                                }
                            }
                        },
                        onFailure = { error ->
                            _errorMessage.value = error.message ?: "Unable to read dropdown choices"
                        }
                    )
                } finally {
                    // _isDecodingShot is cleared by the outer finally.
                }
                return@launch
            }

            var enqueued = false
            try {
                compressShotInPlace(rawFile)
                val bitmap = decodePreviewBitmap(rawFile, MAX_PREVIEW_DIM)
                val (quad, metrics) = try {
                    val detected = cropDetector.detectQuad(bitmap, ImageOrigin.CAMERA)
                    // Prefer the quad detected on the saved image; the live quad is only a fallback.
                    val resolvedQuad = when {
                        !ScreenshotHeuristics.isUndetected(detected) -> detected
                        fallbackQuad != null && !ScreenshotHeuristics.isUndetected(fallbackQuad) ->
                            padQuad(fallbackQuad)
                        else -> detected
                    }
                    val quality = qualityAnalyzer.analyze(bitmap, resolvedQuad)
                    resolvedQuad to quality
                } finally {
                    if (!bitmap.isRecycled) {
                        bitmap.recycle()
                    }
                }

                if (blurGuardEnabled.value && metrics.isBlurry) {
                    fileManager.deleteFileIfExists(rawFile.absolutePath)
                    withContext(Dispatchers.Main) {
                        showWarning(BLUR_WARNING_MESSAGE)
                    }
                    return@launch
                }

                if (MoodleFrameAnalyzer.BLOCK_REPEATS_BY_PICTURE_HASH &&
                    replacePageId == null &&
                    dedupGuardEnabled.value &&
                    metrics.dHash != 0L &&
                    qualityAnalyzer.isNearDuplicate(metrics.dHash, knownHashes.value)
                ) {
                    // Keep the shot instead of silently deleting it: the user may really want it.
                    holdDuplicateShot(HeldDuplicate(rawFile, quad, metrics.dHash, onReplaceOrExternalDropdownDone))
                    // The held file now belongs to the warning card (deleted on dismiss/expiry).
                    enqueued = true
                    return@launch
                }

                val savedPage = submitAutoShot(rawFile, quad, metrics.dHash)
                enqueued = true
                announceAutoShot(savedPage, rawFile, quad, onReplaceOrExternalDropdownDone)
            } catch (ce: CancellationException) {
                // A queued page references this file: only delete when nothing was enqueued.
                if (!enqueued) fileManager.deleteFileIfExists(rawFile.absolutePath)
                throw ce
            } catch (t: Throwable) {
                Log.w(TAG, "Auto capture processing failed", t)
                if (!enqueued) fileManager.deleteFileIfExists(rawFile.absolutePath)
                _errorMessage.value = t.message ?: "Unable to read captured image"
            }
          } finally {
            _isDecodingShot.value = false
          }
        }
    }

    /**
     * Handles an auto-capture burst: scores every shot's sharpness over the card, keeps the
     * sharpest, deletes the rest, and sends the winner through [onAutoPhotoCaptured] (crop,
     * blur guard, OCR queue) exactly like a single auto shot.
     */
    fun onAutoBurstCaptured(
        shots: List<File>,
        fallbackQuad: CropQuad?,
        onReplaceOrExternalDropdownDone: () -> Unit
    ) {
        if (shots.isEmpty()) return
        if (shots.size == 1) {
            onAutoPhotoCaptured(shots.first(), fallbackQuad, onReplaceOrExternalDropdownDone)
            return
        }
        // Set synchronously so a second auto trigger cannot slip in while the burst is scored.
        _isDecodingShot.value = true
        viewModelScope.launch(Dispatchers.Default) {
            var handedOff = false
            try {
                val scores = shots.map { shot ->
                    runCatching { scoreShotSharpness(shot, fallbackQuad) }.getOrDefault(-1f)
                }
                val bestIndex = BurstPicker.sharpestIndex(scores)
                Log.i(TAG, "Burst sharpness ${scores.joinToString()} -> keeping shot ${bestIndex + 1}")
                shots.forEachIndexed { index, shot ->
                    if (index != bestIndex) fileManager.deleteFileIfExists(shot.absolutePath)
                }
                withContext(Dispatchers.Main) {
                    handedOff = true
                    onAutoPhotoCaptured(shots[bestIndex], fallbackQuad, onReplaceOrExternalDropdownDone)
                }
            } catch (ce: CancellationException) {
                if (!handedOff) shots.forEach { fileManager.deleteFileIfExists(it.absolutePath) }
                throw ce
            } catch (t: Throwable) {
                Log.w(TAG, "Burst scoring failed", t)
                if (!handedOff) shots.forEach { fileManager.deleteFileIfExists(it.absolutePath) }
                _errorMessage.value = t.message ?: "Unable to read captured images"
            } finally {
                if (!handedOff) _isDecodingShot.value = false
            }
        }
    }

    /** Laplacian variance over the card region of a small decode of [shot]; higher is sharper. */
    private fun scoreShotSharpness(shot: File, quad: CropQuad?): Float {
        val bitmap = decodePreviewBitmap(shot, BURST_SCORE_DIM)
        try {
            return qualityAnalyzer.analyze(bitmap, quad).laplacianVariance
        } finally {
            if (!bitmap.isRecycled) bitmap.recycle()
        }
    }

    /** A near-duplicate auto shot parked behind the "Capture anyway" action. */
    private data class HeldDuplicate(
        val rawFile: File,
        val quad: CropQuad,
        val dHash: Long,
        val onDone: () -> Unit
    )

    private val _canCaptureAnyway = MutableStateFlow(false)

    /** True while a near-duplicate auto shot is parked and the warning offers "Capture anyway". */
    val canCaptureAnyway: StateFlow<Boolean> = _canCaptureAnyway.asStateFlow()

    private var heldDuplicate: HeldDuplicate? = null
    private var heldDuplicateJob: Job? = null

    private fun holdDuplicateShot(held: HeldDuplicate) {
        discardHeldDuplicate()
        heldDuplicate = held
        _canCaptureAnyway.value = true
        warningAutoClearJob?.cancel()
        _blurOrDupWarning.value = DUPLICATE_WARNING_MESSAGE
        heldDuplicateJob = viewModelScope.launch {
            delay(HELD_DUPLICATE_MS)
            discardHeldDuplicate()
            _blurOrDupWarning.compareAndSet(DUPLICATE_WARNING_MESSAGE, null)
        }
    }

    private fun discardHeldDuplicate() {
        heldDuplicateJob?.cancel()
        heldDuplicateJob = null
        val held = heldDuplicate
        heldDuplicate = null
        _canCaptureAnyway.value = false
        if (held != null) fileManager.deleteFileIfExists(held.rawFile.absolutePath)
    }

    /** Saves the parked near-duplicate auto shot anyway (explicit user override of the guard). */
    fun captureAnyway() {
        val held = heldDuplicate ?: return
        heldDuplicateJob?.cancel()
        heldDuplicateJob = null
        heldDuplicate = null
        _canCaptureAnyway.value = false
        _blurOrDupWarning.value = null
        viewModelScope.launch {
            var enqueued = false
            try {
                val saved = submitAutoShot(held.rawFile, held.quad, held.dHash)
                enqueued = true
                announceAutoShot(saved, held.rawFile, held.quad, held.onDone)
            } catch (ce: CancellationException) {
                if (!enqueued) fileManager.deleteFileIfExists(held.rawFile.absolutePath)
                throw ce
            } catch (t: Throwable) {
                Log.w(TAG, "Capture anyway failed", t)
                if (!enqueued) fileManager.deleteFileIfExists(held.rawFile.absolutePath)
                _errorMessage.value = t.message ?: "Unable to save captured image"
            }
        }
    }

    /** Records the hash and enqueues OCR for an auto shot; returns the saved (pending) page. */
    private suspend fun submitAutoShot(rawFile: File, quad: CropQuad, dHash: Long): QuestionPage {
        if (dHash != 0L) {
            sessionHashes.update { current -> (current + dHash).distinct() }
        }
        val savedPage = repository.enqueueCapturedPage(
            projectId = projectId,
            rawImagePath = rawFile.absolutePath,
            cropQuad = quad,
            filter = RelightFilter.DOCUMENT_CRISP,
            replacePageId = replacePageId,
            perceptualHash = dHash.takeIf { it != 0L }
        )
        _lastSubmittedPageId.value = savedPage.id
        if (dHash != 0L) {
            sessionHashByPageId[savedPage.id] = dHash
        }
        return savedPage
    }

    private suspend fun announceAutoShot(
        savedPage: QuestionPage,
        rawFile: File,
        quad: CropQuad,
        onReplaceOrExternalDropdownDone: () -> Unit
    ) {
        val currentPages = pages.value
        val computedNum = if (replacePageId != null) {
            currentPages.firstOrNull { it.id == replacePageId }?.questionNumber
                ?: (currentPages.size + 1)
        } else {
            (currentPages.maxOfOrNull { it.questionNumber } ?: 0) + 1
        }
        val questionNum = savedPage.questionNumber.takeIf { it > 0 } ?: computedNum
        withContext(Dispatchers.Main) {
            if (replacePageId != null) {
                onReplaceOrExternalDropdownDone()
            } else {
                startTenSecondCaptureBreak(
                    pageId = savedPage.id,
                    questionNum = questionNum,
                    rawImagePath = rawFile.absolutePath,
                    cropQuad = quad
                )
            }
        }
    }

    private fun startTenSecondCaptureBreak(
        pageId: String,
        questionNum: Int,
        rawImagePath: String,
        cropQuad: CropQuad
    ) {
        bannerAutoClearJob?.cancel()
        bannerAutoClearJob = viewModelScope.launch {
            for (sec in EDIT_WINDOW_SECONDS downTo 1) {
                _capturedBanner.value = CapturedBanner(
                    pageId = pageId,
                    title = "✓ Captured Q#$questionNum",
                    subtitle = "Tap preview to crop or edit (${sec}s)",
                    canUndo = true,
                    questionNumber = questionNum,
                    previewImagePath = rawImagePath,
                    cropQuad = cropQuad,
                    phase = CaptureBreakPhase.EDIT_WINDOW,
                    secondsRemaining = sec
                )
                delay(1_000L)
            }
            for (sec in NEXT_COOLDOWN_SECONDS downTo 1) {
                _capturedBanner.value = CapturedBanner(
                    pageId = pageId,
                    title = "Next capture in ${sec}s",
                    subtitle = "10s break after Q#$questionNum · Scanner paused",
                    canUndo = true,
                    questionNumber = questionNum,
                    previewImagePath = null,
                    cropQuad = cropQuad,
                    phase = CaptureBreakPhase.NEXT_COUNTDOWN,
                    secondsRemaining = sec
                )
                delay(1_000L)
            }
            _capturedBanner.value = null
        }
    }

    private fun startNextCooldownOnly(pageId: String, questionNum: Int) {
        bannerAutoClearJob?.cancel()
        bannerAutoClearJob = viewModelScope.launch {
            for (sec in NEXT_COOLDOWN_SECONDS downTo 1) {
                _capturedBanner.value = CapturedBanner(
                    pageId = pageId,
                    title = "✓ Saved Q#$questionNum · Next capture in ${sec}s",
                    subtitle = "Scanner paused between shots",
                    canUndo = false,
                    questionNumber = questionNum,
                    phase = CaptureBreakPhase.NEXT_COUNTDOWN,
                    secondsRemaining = sec
                )
                delay(1_000L)
            }
            _capturedBanner.value = null
        }
    }

    private fun showCapturedBanner(banner: CapturedBanner) {
        bannerAutoClearJob?.cancel()
        _capturedBanner.value = banner
        bannerAutoClearJob = viewModelScope.launch {
            delay(AUTO_BANNER_DURATION_MS)
            _capturedBanner.compareAndSet(banner, null)
        }
    }

    private fun showWarning(message: String) {
        warningAutoClearJob?.cancel()
        _blurOrDupWarning.value = message
        warningAutoClearJob = viewModelScope.launch {
            delay(WARNING_DURATION_MS)
            _blurOrDupWarning.compareAndSet(message, null)
        }
    }

    /** Dismisses any active blur or duplicate capture warning. */
    fun clearWarning() {
        discardHeldDuplicate()
        warningAutoClearJob?.cancel()
        _blurOrDupWarning.value = null
    }

    /** Updates the perspective crop quad for the current pending shot. */
    fun updateQuad(quad: CropQuad) {
        _pendingCapture.update { current -> current?.copy(cropQuad = quad) }
    }

    /** Updates the relight filter for the current pending shot. */
    fun updateFilter(filter: RelightFilter) {
        _pendingCapture.update { current -> current?.copy(filter = filter) }
    }

    /** Dismisses any transient capture error message. */
    fun clearError() {
        _errorMessage.value = null
    }

    /**
     * Discards the current pending photo, deletes its raw file (or deletes the saved page if
     * opened from the post-capture edit window), recycles the preview bitmap, and returns to
     * the live viewfinder.
     */
    fun retakePending() {
        val pending = _pendingCapture.value ?: return
        _pendingCapture.value = null
        if (pending.isEditingSavedPage) {
            if (_lastSubmittedPageId.value == pending.pageId) {
                _lastSubmittedPageId.value = null
            }
            val removedHash = sessionHashByPageId.remove(pending.pageId)
            if (removedHash != null) {
                sessionHashes.update { list -> list.filterNot { it == removedHash } }
            }
            viewModelScope.launch {
                repository.deletePage(pending.pageId)
            }
        } else {
            viewModelScope.launch(Dispatchers.IO) {
                fileManager.deleteFileIfExists(pending.rawFile.absolutePath)
            }
        }
    }

    /**
     * Enqueues the confirmed shot for background processing, clears the review sheet immediately
     * so rapid-fire capture can continue, and optionally navigates to project review.
     */
    fun confirmPending(goToReviewAfter: Boolean, onNavigateReview: () -> Unit) {
        val pending = _pendingCapture.value ?: return
        _pendingCapture.value = null
        if (pending.dHash != 0L) {
            sessionHashes.update { current -> (current + pending.dHash).distinct() }
        }

        val targetReplaceId = if (pending.isEditingSavedPage) pending.pageId else replacePageId
        viewModelScope.launch {
            val savedPage = repository.enqueueCapturedPage(
                projectId = projectId,
                rawImagePath = pending.rawFile.absolutePath,
                cropQuad = pending.cropQuad,
                filter = pending.filter,
                replacePageId = targetReplaceId,
                perceptualHash = pending.dHash.takeIf { it != 0L }
            )
            _lastSubmittedPageId.value = savedPage.id
            if (pending.dHash != 0L) {
                sessionHashByPageId[savedPage.id] = pending.dHash
            }
            if (goToReviewAfter || replacePageId != null) {
                onNavigateReview()
            } else {
                val questionNum = pending.questionNumberOverride
                    ?: savedPage.questionNumber.takeIf { it > 0 }
                    ?: pages.value.size
                if (autoCaptureEnabled.value) {
                    startNextCooldownOnly(savedPage.id, questionNum)
                } else {
                    showCapturedBanner(
                        CapturedBanner(
                            pageId = savedPage.id,
                            title = "✓ Captured Q#$questionNum",
                            subtitle = "Moving to next question · OCR running",
                            questionNumber = questionNum
                        )
                    )
                }
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        bannerAutoClearJob?.cancel()
        warningAutoClearJob?.cancel()
        discardHeldDuplicate()
        val pending = _pendingCapture.value
        _pendingCapture.value = null
        // Never delete the raw image of an already-saved page opened for editing.
        if (pending != null && !pending.isEditingSavedPage) {
            fileManager.deleteFileIfExists(pending.rawFile.absolutePath)
        }
    }

    private fun decodePreviewBitmap(rawFile: File, maxDim: Int): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(rawFile.absolutePath, bounds)
        val rawMax = maxOf(bounds.outWidth, bounds.outHeight)
        var sampleSize = 1
        while (rawMax / sampleSize > maxDim * 2) {
            sampleSize *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = BitmapFactory.decodeFile(rawFile.absolutePath, decodeOpts)
            ?: throw IllegalStateException("Unable to decode captured photo")

        val orientation = runCatching {
            ExifInterface(rawFile.absolutePath).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

        val matrix = exifMatrix(orientation)
        val oriented = if (matrix.isIdentity) {
            decoded
        } else {
            val rotated = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
            if (rotated !== decoded) decoded.recycle()
            rotated
        }

        val orientedMax = maxOf(oriented.width, oriented.height)
        if (orientedMax <= maxDim) return oriented

        val scale = maxDim.toFloat() / orientedMax.toFloat()
        val targetW = (oriented.width * scale).toInt().coerceAtLeast(1)
        val targetH = (oriented.height * scale).toInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(oriented, targetW, targetH, true)
        if (scaled !== oriented) oriented.recycle()
        return scaled
    }

    private fun padQuad(q: CropQuad, padX: Float = 0.018f, padY: Float = 0.014f): CropQuad {
        val left = (minOf(q.topLeft.x, q.bottomLeft.x) - padX).coerceIn(0f, 1f)
        val top = (minOf(q.topLeft.y, q.topRight.y) - padY).coerceIn(0f, 1f)
        val right = (maxOf(q.topRight.x, q.bottomRight.x) + padX).coerceIn(0f, 1f)
        val bottom = (maxOf(q.bottomLeft.y, q.bottomRight.y) + padY).coerceIn(0f, 1f)
        return CropQuad(
            topLeft = com.resyst.qscan.domain.model.PointF2(left, top),
            topRight = com.resyst.qscan.domain.model.PointF2(right, top),
            bottomRight = com.resyst.qscan.domain.model.PointF2(right, bottom),
            bottomLeft = com.resyst.qscan.domain.model.PointF2(left, bottom)
        )
    }

    private fun exifMatrix(orientation: Int): Matrix = Matrix().apply {
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> postScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> postRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                postRotate(90f)
                postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_90 -> postRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                postRotate(270f)
                postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_270 -> postRotate(270f)
        }
    }

    companion object {
        private const val TAG = "CaptureViewModel"
        const val EDIT_WINDOW_SECONDS = 5
        const val NEXT_COOLDOWN_SECONDS = 5
        private const val MAX_PREVIEW_DIM = 1200
        private const val BURST_SCORE_DIM = 1000
        private const val AUTO_BANNER_DURATION_MS = 4_500L
        private const val WARNING_DURATION_MS = 4_000L
        private const val HELD_DUPLICATE_MS = 8_000L
        private const val BLUR_WARNING_MESSAGE =
            "Photo captured was blurry — please hold steady and retake"
        private const val DUPLICATE_WARNING_MESSAGE =
            "Already captured — move camera to the next question"
    }
}
