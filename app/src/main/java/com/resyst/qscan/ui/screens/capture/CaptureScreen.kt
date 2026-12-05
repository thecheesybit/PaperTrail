package com.resyst.qscan.ui.screens.capture

import android.Manifest
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.view.MotionEvent
import android.view.OrientationEventListener
import android.view.Surface
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import android.util.Log
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ArrowDropDownCircle
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CropFree
import androidx.compose.material.icons.rounded.FlashOff
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.HourglassTop
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Snackbar
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import coil.compose.AsyncImage
import com.resyst.qscan.data.imaging.AlignmentStatus
import com.resyst.qscan.data.imaging.FrameGuidance
import com.resyst.qscan.data.imaging.GalleryImporter
import com.resyst.qscan.data.imaging.BurstPicker
import com.resyst.qscan.data.imaging.MoodleFrameAnalyzer
import com.resyst.qscan.di.AppContainer
import com.resyst.qscan.ui.components.GalleryImportState
import com.resyst.qscan.ui.components.GalleryImportStatusCard
import com.resyst.qscan.domain.model.CropQuad
import com.resyst.qscan.domain.model.ProcessingMode
import com.resyst.qscan.domain.model.QuestionPage
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Rapid-fire CameraX capture screen with live Moodle card alignment guidance,
 * auto-capture stability lock-ring, OCR background status, torch control, and
 * manual crop/relight review mode.
 */
@Composable
fun CaptureScreen(
    projectId: String,
    replacePageId: String?,
    dropdownForPageId: String? = null,
    container: AppContainer,
    onFinishedToProject: (String) -> Unit,
    onBack: () -> Unit
) {
    val viewModel: CaptureViewModel = viewModel(
        key = "capture_${projectId}_${replacePageId ?: "new"}_${dropdownForPageId ?: "page"}",
        factory = viewModelFactory {
            initializer {
                CaptureViewModel(
                    projectId = projectId,
                    replacePageId = replacePageId,
                    dropdownForPageId = dropdownForPageId,
                    repository = container.repository,
                    fileManager = container.fileManager,
                    cropDetector = container.documentCropDetector,
                    qualityAnalyzer = container.imageQualityAnalyzer,
                    imageCompressor = container.imageCompressor,
                    galleryImporter = container.createGalleryImporter()
                )
            }
        }
    )

    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val mainExecutor = remember(context) { ContextCompat.getMainExecutor(context) }
    val focusController = remember(mainExecutor) { CameraFocusController(mainExecutor) }

    val project by viewModel.project.collectAsStateWithLifecycle()
    val pages by viewModel.pages.collectAsStateWithLifecycle()
    val pendingCapture by viewModel.pendingCapture.collectAsStateWithLifecycle()
    val isDecodingShot by viewModel.isDecodingShot.collectAsStateWithLifecycle()
    val errorMessage by viewModel.errorMessage.collectAsStateWithLifecycle()
    val autoCaptureEnabled by viewModel.autoCaptureEnabled.collectAsStateWithLifecycle()
    val dedupGuardEnabled by viewModel.dedupGuardEnabled.collectAsStateWithLifecycle()
    val knownHashes by viewModel.knownHashes.collectAsStateWithLifecycle()
    val blurOrDupWarning by viewModel.blurOrDupWarning.collectAsStateWithLifecycle()
    val capturedBanner by viewModel.capturedBanner.collectAsStateWithLifecycle()
    val pendingDropdownPrompt by viewModel.pendingDropdownPrompt.collectAsStateWithLifecycle()
    val activeDropdownPageId by viewModel.activeDropdownPageId.collectAsStateWithLifecycle()
    val galleryImportState by viewModel.galleryImportState.collectAsStateWithLifecycle()

    val effectiveDropdownId = activeDropdownPageId ?: dropdownForPageId
    val isDropdownMode = effectiveDropdownId != null
    val effectiveAutoCapture = autoCaptureEnabled && effectiveDropdownId == null

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    var permissionRequestedOnce by remember { mutableStateOf(false) }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPermission = granted
        permissionRequestedOnce = true
    }

    // Photo Picker (no storage permission). Multi-pick keeps the user's selection order.
    val multiPickLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(GalleryImporter.MAX_ITEMS)
    ) { uris ->
        if (uris.isNotEmpty()) viewModel.importFromGallery(uris)
    }
    val singlePickLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            viewModel.importFromGallery(listOf(uri)) { onFinishedToProject(projectId) }
        }
    }
    val imageOnlyRequest = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
    val isImporting = galleryImportState is GalleryImportState.Running

    LaunchedEffect(Unit) {
        if (!hasCameraPermission && !permissionRequestedOnce) {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    var isWritingImage by remember { mutableStateOf(false) }
    var isTorchOn by remember { mutableStateOf(false) }
    var cameraError by remember { mutableStateOf<String?>(null) }
    var boundCamera by remember { mutableStateOf<Camera?>(null) }
    var imageCapture by remember { mutableStateOf<ImageCapture?>(null) }
    var frameGuidance by remember { mutableStateOf<FrameGuidance?>(null) }
    val latestThumbPath = remember(pages) {
        pages.lastOrNull()?.let { page ->
            page.enhancedImagePath?.takeIf { it.isNotBlank() }
                ?: page.rawImagePath.takeIf { it.isNotBlank() }
        }
    }

    lateinit var analyzer: MoodleFrameAnalyzer

    val isBreakActive = capturedBanner?.phase == CaptureBreakPhase.EDIT_WINDOW ||
        capturedBanner?.phase == CaptureBreakPhase.NEXT_COUNTDOWN

    val triggerCapture: (ImageCapture, Boolean, CropQuad?) -> Unit = { capture, isAutoRoute, fallbackQuad ->
        if (!isWritingImage && !isDecodingShot && !viewModel.isDecodingShot.value && pendingCapture == null) {
            isWritingImage = true
            analyzer.markCapturedCooldown()
            val (pageId, targetFile) = viewModel.createTargetFileForShot()
            captureShotToFile(
                imageCapture = capture,
                targetFile = targetFile,
                executor = mainExecutor,
                onSaved = {
                    isWritingImage = false
                    if (isAutoRoute) {
                        viewModel.onAutoPhotoCaptured(targetFile, fallbackQuad) {
                            onFinishedToProject(projectId)
                        }
                    } else {
                        viewModel.onPhotoCaptured(pageId, targetFile)
                    }
                },
                onFailed = { message ->
                    isWritingImage = false
                    targetFile.delete()
                    cameraError = message
                }
            )
        }
    }

    // Auto-capture: a quick burst of full-resolution shots; the sharpest one is kept.
    val triggerBurstCapture: (ImageCapture, CropQuad?) -> Unit = { capture, fallbackQuad ->
        if (!isWritingImage && !isDecodingShot && !viewModel.isDecodingShot.value && pendingCapture == null) {
            isWritingImage = true
            analyzer.markCapturedCooldown()
            val targets = List(BurstPicker.BURST_SHOTS) { viewModel.createTargetFileForShot().second }
            captureBurstToFiles(
                imageCapture = capture,
                targetFiles = targets,
                executor = mainExecutor,
                onDone = { saved, lastError ->
                    isWritingImage = false
                    if (saved.isEmpty()) {
                        cameraError = lastError ?: "Photo capture failed"
                    } else {
                        viewModel.onAutoBurstCaptured(saved, fallbackQuad) {
                            onFinishedToProject(projectId)
                        }
                    }
                }
            )
        }
    }

    val latestGuidanceHandler by rememberUpdatedState<(FrameGuidance) -> Unit> { guidance ->
        frameGuidance = guidance
        guidance.refocusAt?.let { point ->
            focusController.focusAtNormalized(point.x, point.y)
        }
        if (guidance.shouldAutoCapture &&
            effectiveAutoCapture &&
            pendingDropdownPrompt == null &&
            !isWritingImage &&
            !isDecodingShot &&
            !isBreakActive &&
            !analyzer.isPaused &&
            pendingCapture == null &&
            hasCameraPermission
        ) {
            val capture = imageCapture
            if (capture != null) {
                triggerBurstCapture(capture, guidance.detectedQuad)
            }
        }
    }

    analyzer = remember(mainExecutor, container.imageQualityAnalyzer) {
        MoodleFrameAnalyzer(qualityAnalyzer = container.imageQualityAnalyzer) { guidance ->
            mainExecutor.execute {
                latestGuidanceHandler(guidance)
            }
        }
    }

    LaunchedEffect(analyzer, effectiveAutoCapture) {
        analyzer.autoCaptureEnabled = effectiveAutoCapture
    }

    // While a focus sweep moves the lens, auto-capture waits; once it locks, capture may fire.
    LaunchedEffect(analyzer, focusController) {
        focusController.onSweepStarted = {
            analyzer.focusBusyUntilMs =
                System.currentTimeMillis() + MoodleFrameAnalyzer.FOCUS_SWEEP_TIMEOUT_MS
        }
        focusController.onSweepFinished = {
            analyzer.focusBusyUntilMs = System.currentTimeMillis() + FOCUS_SETTLE_AFTER_LOCK_MS
        }
    }

    LaunchedEffect(analyzer, knownHashes, dedupGuardEnabled, replacePageId, effectiveDropdownId) {
        analyzer.knownHashes = knownHashes
        analyzer.dedupGuardEnabled = dedupGuardEnabled && replacePageId == null && effectiveDropdownId == null
    }

    LaunchedEffect(analyzer, pendingCapture, isWritingImage, hasCameraPermission, pendingDropdownPrompt, isBreakActive) {
        val shouldPause = pendingCapture != null ||
            isWritingImage ||
            !hasCameraPermission ||
            pendingDropdownPrompt != null ||
            isBreakActive
        analyzer.isPaused = shouldPause
        if (!shouldPause) {
            analyzer.markCapturedCooldown()
        }
    }

    val totalCount = project?.pageCount ?: pages.size
    val processedCount = project?.processedCount ?: pages.count {
        it.mode == ProcessingMode.TEXT_EXTRACTED ||
            it.mode == ProcessingMode.HYBRID_DIAGRAM ||
            it.mode == ProcessingMode.IMAGE_FALLBACK
    }
    val nextQuestionNum = remember(pages, replacePageId, effectiveDropdownId) {
        when {
            effectiveDropdownId != null ->
                pages.firstOrNull { it.id == effectiveDropdownId }?.questionNumber ?: (pages.size + 1)
            replacePageId != null ->
                pages.firstOrNull { it.id == replacePageId }?.questionNumber ?: (pages.size + 1)
            else ->
                (pages.maxOfOrNull { it.questionNumber } ?: 0) + 1
        }
    }

    // Ensure torch turns off while reviewing a captured crop sheet
    LaunchedEffect(pendingCapture) {
        if (pendingCapture != null && isTorchOn) {
            boundCamera?.cameraControl?.enableTorch(false)
            isTorchOn = false
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        if (!hasCameraPermission) {
            CameraPermissionPrompt(
                onGrantClick = { permissionLauncher.launch(Manifest.permission.CAMERA) },
                onBackClick = onBack,
                modifier = Modifier.align(Alignment.Center)
            )
        } else {
            CameraPreviewHost(
                lifecycleOwner = lifecycleOwner,
                analyzer = analyzer,
                focusController = focusController,
                onCameraReady = { cam, capture ->
                    boundCamera = cam
                    imageCapture = capture
                    cameraError = null
                },
                onCameraError = { msg ->
                    cameraError = msg
                },
                modifier = Modifier.fillMaxSize()
            )

            // Subtle baseline document framing guide lines
            FramingGuideOverlay(modifier = Modifier.fillMaxSize())

            // Live detected Moodle question card corner brackets
            LiveMoodleQuadOverlay(
                guidance = frameGuidance,
                modifier = Modifier.fillMaxSize()
            )

            val countdownSec = if (
                effectiveAutoCapture &&
                pendingCapture == null &&
                pendingDropdownPrompt == null &&
                !isBreakActive &&
                !isWritingImage
            ) {
                frameGuidance?.countdownSeconds
            } else {
                null
            }

            // Top overlay bar, guidance/dropdown instruction pill, + upper-center 3·2·1 countdown badge
            Column(
                modifier = Modifier.align(Alignment.TopCenter),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                CaptureTopOverlay(
                    projectTitle = project?.name ?: "Scan Project",
                    questionNumber = nextQuestionNum,
                    processedCount = processedCount,
                    totalCount = totalCount,
                    autoCaptureEnabled = effectiveAutoCapture,
                    isDropdownMode = isDropdownMode,
                    guidance = frameGuidance,
                    capturedBanner = capturedBanner,
                    isTorchOn = isTorchOn,
                    hasFlash = boundCamera?.cameraInfo?.hasFlashUnit() == true,
                    onToggleAutoCapture = viewModel::toggleAutoCapture,
                    onCancelDropdown = {
                        val id = effectiveDropdownId ?: return@CaptureTopOverlay
                        if (dropdownForPageId == null) {
                            viewModel.dismissDropdownPrompt(id)
                        } else {
                            onBack()
                        }
                    },
                    onToggleTorch = {
                        val cam = boundCamera ?: return@CaptureTopOverlay
                        if (cam.cameraInfo.hasFlashUnit()) {
                            val nextState = !isTorchOn
                            cam.cameraControl.enableTorch(nextState)
                            isTorchOn = nextState
                        }
                    },
                    onReviewClick = { onFinishedToProject(projectId) },
                    onBackClick = onBack,
                    galleryEnabled = !isDropdownMode && !isImporting && pendingCapture == null,
                    onGalleryClick = {
                        if (replacePageId != null) {
                            singlePickLauncher.launch(imageOnlyRequest)
                        } else {
                            multiPickLauncher.launch(imageOnlyRequest)
                        }
                    }
                )

                AnimatedVisibility(
                    visible = countdownSec != null,
                    enter = fadeIn() + scaleIn(initialScale = 0.88f),
                    exit = fadeOut() + scaleOut(targetScale = 0.88f)
                ) {
                    if (countdownSec != null) {
                        CountdownBadge(
                            secondsRemaining = countdownSec,
                            modifier = Modifier.padding(top = 8.dp)
                        )
                    }
                }
            }

            // Real-time in-camera dropdown detection prompt card
            val dropdownPage = pendingDropdownPrompt
            AnimatedVisibility(
                visible = dropdownPage != null && pendingCapture == null,
                enter = fadeIn() + scaleIn(initialScale = 0.94f),
                exit = fadeOut() + scaleOut(targetScale = 0.94f),
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 24.dp)
            ) {
                if (dropdownPage != null) {
                    InCameraDropdownPromptCard(
                        page = dropdownPage,
                        onScanDropdown = { viewModel.acceptDropdownScan(dropdownPage.id) },
                        onSkip = { viewModel.dismissDropdownPrompt(dropdownPage.id) }
                    )
                }
            }

            // Bottom shutter area with Adobe Scan-style thumbnail stack, stability lock-ring, + 10s break preview
            CaptureBottomOverlay(
                isBusy = isWritingImage || isDecodingShot,
                isShutterDisabled = isWritingImage || isDecodingShot || pendingDropdownPrompt != null,
                isReplacing = replacePageId != null,
                isDropdownMode = isDropdownMode,
                autoCaptureEnabled = effectiveAutoCapture,
                guidance = frameGuidance,
                blurOrDupWarning = blurOrDupWarning,
                capturedBanner = capturedBanner,
                latestPageThumbPath = latestThumbPath,
                totalCount = totalCount,
                onDismissWarning = viewModel::clearWarning,
                onUndoLastCapture = viewModel::undoLastAutoCapture,
                onEditCaptured = viewModel::openCapturedForEdit,
                onSkipBreak = viewModel::skipCaptureBreak,
                onReviewClick = { onFinishedToProject(projectId) },
                onCaptureClick = {
                    val capture = imageCapture ?: return@CaptureBottomOverlay
                    triggerCapture(
                        capture,
                        effectiveAutoCapture || isDropdownMode,
                        frameGuidance?.detectedQuad
                    )
                },
                modifier = Modifier.align(Alignment.BottomCenter)
            )
        }

        GalleryImportStatusCard(
            state = galleryImportState,
            onDismiss = viewModel::dismissGalleryImport,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(start = 16.dp, end = 16.dp, bottom = 190.dp)
        )

        val activeError = errorMessage ?: cameraError
        if (activeError != null && pendingCapture == null) {
            Snackbar(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 104.dp),
                action = {
                    TextButton(
                        onClick = {
                            viewModel.clearError()
                            cameraError = null
                        }
                    ) {
                        Text("Dismiss")
                    }
                }
            ) {
                Text(activeError)
            }
        }

        // Adobe Scan-style crop + relight sheet when a shot is pending confirmation or reopened from 5s preview
        val activePending = pendingCapture
        if (activePending != null) {
            CropReviewSheet(
                pending = activePending,
                questionNumber = activePending.questionNumberOverride ?: nextQuestionNum,
                onQuadChange = viewModel::updateQuad,
                onFilterChange = viewModel::updateFilter,
                onRetake = viewModel::retakePending,
                onConfirmNext = {
                    viewModel.confirmPending(goToReviewAfter = false) {
                        onFinishedToProject(projectId)
                    }
                },
                onConfirmFinish = {
                    viewModel.confirmPending(goToReviewAfter = true) {
                        onFinishedToProject(projectId)
                    }
                }
            )
        }
    }
}

@Composable
private fun CameraPreviewHost(
    lifecycleOwner: androidx.lifecycle.LifecycleOwner,
    analyzer: MoodleFrameAnalyzer,
    focusController: CameraFocusController,
    onCameraReady: (Camera, ImageCapture) -> Unit,
    onCameraError: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val previewView = remember {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            // Tap anywhere on the preview to focus there and lock.
            setOnTouchListener { view, event ->
                if (event.action == MotionEvent.ACTION_UP) {
                    focusController.focusAtViewPoint(event.x, event.y)
                    view.performClick()
                }
                true
            }
        }.also { focusController.previewView = it }
    }

    var cameraProvider by remember { mutableStateOf<ProcessCameraProvider?>(null) }
    var activeCapture by remember { mutableStateOf<ImageCapture?>(null) }
    var activeAnalysis by remember { mutableStateOf<ImageAnalysis?>(null) }
    var trackedRotation by remember { mutableStateOf<Int?>(null) }

    // Continuous hardware orientation listener so portrait and landscape captures both auto-rotate accurately
    DisposableEffect(context) {
        val orientationListener = object : OrientationEventListener(context) {
            override fun onOrientationChanged(orientation: Int) {
                if (orientation == ORIENTATION_UNKNOWN) return
                val candidate = when {
                    orientation >= 315 || orientation < 45 -> Surface.ROTATION_0
                    orientation < 135 -> Surface.ROTATION_270
                    orientation < 225 -> Surface.ROTATION_180
                    else -> Surface.ROTATION_90
                }
                val current = trackedRotation
                // Hysteresis: only leave the current sector once the device is clearly past the
                // boundary (>= 20 degrees), so rotation does not flip mid-countdown.
                val newRotation = if (current == null || current == candidate) {
                    candidate
                } else {
                    val centre = when (current) {
                        Surface.ROTATION_0 -> 0
                        Surface.ROTATION_270 -> 90
                        Surface.ROTATION_180 -> 180
                        else -> 270
                    }
                    val diff = abs(((orientation - centre + 540) % 360) - 180)
                    if (diff >= SECTOR_HALF_WIDTH_DEG + ROTATION_HYSTERESIS_DEG) candidate else current
                }
                if (trackedRotation != newRotation) {
                    trackedRotation = newRotation
                    activeCapture?.targetRotation = newRotation
                    activeAnalysis?.targetRotation = newRotation
                }
            }
        }
        if (orientationListener.canDetectOrientation()) {
            orientationListener.enable()
        }
        onDispose {
            orientationListener.disable()
        }
    }

    DisposableEffect(lifecycleOwner, previewView, analyzer) {
        val providerFuture = ProcessCameraProvider.getInstance(context)
        val mainExecutor = ContextCompat.getMainExecutor(context)
        val analysisExecutor = Executors.newSingleThreadExecutor()
        var isDisposed = false

        fun bindUseCases(attempt: Int) {
            if (isDisposed) return
            val viewPort = previewView.viewPort
            if (viewPort == null && attempt < VIEWPORT_MAX_ATTEMPTS) {
                // PreviewView has not been laid out yet; wait so every use case shares one viewport.
                previewView.postDelayed({ bindUseCases(attempt + 1) }, VIEWPORT_RETRY_DELAY_MS)
                return
            }
            if (viewPort == null) {
                Log.w(CAMERA_TAG, "PreviewView viewPort unavailable; binding without shared viewport")
            }
            try {
                val provider = providerFuture.get()
                cameraProvider = provider

                val initialRotation = trackedRotation
                    ?: previewView.display?.rotation
                    ?: Surface.ROTATION_0
                val preview = Preview.Builder().build().also {
                    it.surfaceProvider = previewView.surfaceProvider
                }
                val captureResolution = ResolutionSelector.Builder()
                    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                    .setResolutionStrategy(
                        // ~12 MP is plenty for screen OCR; avoids 50-200 MP sensors stalling decode/OOM.
                        ResolutionStrategy(
                            android.util.Size(4032, 3024),
                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER
                        )
                    )
                    .build()
                val analysisResolution = ResolutionSelector.Builder()
                    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                    .build()
                // Minimize latency: the shutter fires at once instead of running its own focus and
                // exposure pre-capture (focus is already locked by CameraFocusController).
                val capture = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .setJpegQuality(CAPTURE_JPEG_QUALITY)
                    .setResolutionSelector(captureResolution)
                    .setTargetRotation(initialRotation)
                    .build()
                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setResolutionSelector(analysisResolution)
                    .setTargetRotation(initialRotation)
                    .build()
                    .also {
                        it.setAnalyzer(analysisExecutor, analyzer)
                    }
                activeCapture = capture
                activeAnalysis = analysis

                val useCaseGroupBuilder = UseCaseGroup.Builder()
                    .addUseCase(preview)
                    .addUseCase(capture)
                    .addUseCase(analysis)
                viewPort?.let { useCaseGroupBuilder.setViewPort(it) }

                provider.unbindAll()
                val camera = provider.bindToLifecycle(
                    lifecycleOwner,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    useCaseGroupBuilder.build()
                )
                focusController.camera = camera
                onCameraReady(camera, capture)
                // Focus once at the centre and lock, so continuous autofocus never hunts.
                previewView.postDelayed({
                    if (!isDisposed) focusController.focusAtNormalized(0.5f, 0.5f)
                }, INITIAL_FOCUS_DELAY_MS)
            } catch (t: Throwable) {
                Log.e(CAMERA_TAG, "Unable to start camera", t)
                onCameraError(t.message ?: "Unable to start camera")
            }
        }

        val listener = Runnable {
            previewView.post { bindUseCases(0) }
        }
        providerFuture.addListener(listener, mainExecutor)

        onDispose {
            isDisposed = true
            focusController.camera = null
            activeCapture = null
            activeAnalysis = null
            runCatching { cameraProvider?.unbindAll() }
            analysisExecutor.shutdown()
        }
    }

    AndroidView(
        factory = { previewView },
        modifier = modifier
    )
}

private const val CAMERA_TAG = "CaptureScreen"
private const val VIEWPORT_MAX_ATTEMPTS = 40
private const val VIEWPORT_RETRY_DELAY_MS = 50L
private const val SECTOR_HALF_WIDTH_DEG = 45
private const val ROTATION_HYSTERESIS_DEG = 20
private const val INITIAL_FOCUS_DELAY_MS = 500L
private const val FOCUS_SETTLE_AFTER_LOCK_MS = 80L
private const val CAPTURE_JPEG_QUALITY = 95

/**
 * Takes [targetFiles].size photos one after another (each starts when the previous is saved) and
 * reports the files that were written. A failed shot is skipped; the burst still finishes.
 */
private fun captureBurstToFiles(
    imageCapture: ImageCapture,
    targetFiles: List<File>,
    executor: java.util.concurrent.Executor,
    onDone: (saved: List<File>, lastError: String?) -> Unit
) {
    val saved = ArrayList<File>(targetFiles.size)
    var lastError: String? = null
    fun shoot(index: Int) {
        if (index >= targetFiles.size) {
            onDone(saved, lastError)
            return
        }
        val file = targetFiles[index]
        captureShotToFile(
            imageCapture = imageCapture,
            targetFile = file,
            executor = executor,
            onSaved = {
                saved += file
                shoot(index + 1)
            },
            onFailed = { message ->
                file.delete()
                lastError = message
                shoot(index + 1)
            }
        )
    }
    shoot(0)
}

private fun captureShotToFile(
    imageCapture: ImageCapture,
    targetFile: File,
    executor: java.util.concurrent.Executor,
    onSaved: () -> Unit,
    onFailed: (String) -> Unit
) {
    val outputOptions = ImageCapture.OutputFileOptions.Builder(targetFile).build()
    imageCapture.takePicture(
        outputOptions,
        executor,
        object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                onSaved()
            }

            override fun onError(exception: ImageCaptureException) {
                onFailed(exception.message ?: "Photo capture failed")
            }
        }
    )
}

@Composable
private fun LiveMoodleQuadOverlay(
    guidance: FrameGuidance?,
    modifier: Modifier = Modifier
) {
    val quad = guidance?.detectedQuad
    val status = guidance?.status
    if (quad == null || status == null || status == AlignmentStatus.NO_CARD) {
        return
    }

    val targetColor = alignmentStatusColor(status)
    val animatedColor by animateColorAsState(
        targetValue = targetColor,
        label = "quadColor"
    )
    val path = remember { Path() }

    Canvas(modifier = modifier) {
        val tl = Offset(quad.topLeft.x.coerceIn(0f, 1f) * size.width, quad.topLeft.y.coerceIn(0f, 1f) * size.height)
        val tr = Offset(quad.topRight.x.coerceIn(0f, 1f) * size.width, quad.topRight.y.coerceIn(0f, 1f) * size.height)
        val br = Offset(quad.bottomRight.x.coerceIn(0f, 1f) * size.width, quad.bottomRight.y.coerceIn(0f, 1f) * size.height)
        val bl = Offset(quad.bottomLeft.x.coerceIn(0f, 1f) * size.width, quad.bottomLeft.y.coerceIn(0f, 1f) * size.height)

        path.reset()
        path.moveTo(tl.x, tl.y)
        path.lineTo(tr.x, tr.y)
        path.lineTo(br.x, br.y)
        path.lineTo(bl.x, bl.y)
        path.close()

        val cornerEffect = PathEffect.cornerPathEffect(12.dp.toPx())
        // Light outline so Moodle text inside the detected card remains completely unobscured
        drawPath(
            path = path,
            color = animatedColor.copy(alpha = 0.45f),
            style = Stroke(
                width = 1.6.dp.toPx(),
                cap = StrokeCap.Round,
                join = StrokeJoin.Round,
                pathEffect = cornerEffect
            )
        )

        val bracketLen = 22.dp.toPx()
        val bracketStroke = 3.dp.toPx()
        val corners = listOf(
            Triple(tl, tr, bl),
            Triple(tr, tl, br),
            Triple(br, tr, bl),
            Triple(bl, tl, br)
        )
        for ((corner, adjA, adjB) in corners) {
            drawQuadCornerArm(corner, adjA, bracketLen, animatedColor, bracketStroke)
            drawQuadCornerArm(corner, adjB, bracketLen, animatedColor, bracketStroke)
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawQuadCornerArm(
    corner: Offset,
    adjacent: Offset,
    length: Float,
    color: Color,
    strokeWidth: Float
) {
    val dx = adjacent.x - corner.x
    val dy = adjacent.y - corner.y
    val dist = hypot(dx.toDouble(), dy.toDouble()).toFloat()
    if (dist <= 1f) return
    val clamped = length.coerceAtMost(dist * 0.35f)
    val end = Offset(corner.x + (dx / dist) * clamped, corner.y + (dy / dist) * clamped)
    drawLine(
        color = color,
        start = corner,
        end = end,
        strokeWidth = strokeWidth,
        cap = StrokeCap.Round
    )
}

private fun alignmentStatusColor(status: AlignmentStatus?): Color = when (status) {
    AlignmentStatus.ALIGNING, AlignmentStatus.LOCKED -> EmeraldAccent
    AlignmentStatus.TOO_FAR, AlignmentStatus.OFF_CENTER, AlignmentStatus.BLURRY -> TangerineAccent
    AlignmentStatus.DUPLICATE -> DuplicateSlateBlue
    AlignmentStatus.NO_CARD, null -> Color(0xFFD5DCE2)
}

@Composable
private fun CaptureTopOverlay(
    projectTitle: String,
    questionNumber: Int,
    processedCount: Int,
    totalCount: Int,
    autoCaptureEnabled: Boolean,
    isDropdownMode: Boolean,
    guidance: FrameGuidance?,
    capturedBanner: CapturedBanner?,
    isTorchOn: Boolean,
    hasFlash: Boolean,
    onToggleAutoCapture: () -> Unit,
    onCancelDropdown: () -> Unit,
    onToggleTorch: () -> Unit,
    onReviewClick: () -> Unit,
    onBackClick: () -> Unit,
    galleryEnabled: Boolean,
    onGalleryClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        Color(0xCC0B0E11),
                        Color(0x660B0E11),
                        Color.Transparent
                    )
                )
            )
            .statusBarsPadding()
            .padding(horizontal = 12.dp, vertical = if (isLandscape) 6.dp else 10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                IconButton(onClick = onBackClick) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "Back",
                        tint = Color.White
                    )
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = projectTitle,
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.22f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.6f))
                    ) {
                        val badgeLabel = if (isDropdownMode) {
                            "Q#$questionNumber · Dropdown Choices"
                        } else {
                            "Question #$questionNumber"
                        }
                        Text(
                            text = badgeLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFFA6F5C4),
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                        )
                    }
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                IconButton(onClick = onGalleryClick, enabled = galleryEnabled) {
                    Icon(
                        imageVector = Icons.Rounded.PhotoLibrary,
                        contentDescription = "Import from gallery",
                        tint = if (galleryEnabled) Color.White else Color(0x66FFFFFF)
                    )
                }
                if (hasFlash) {
                    IconButton(onClick = onToggleTorch) {
                        Icon(
                            imageVector = if (isTorchOn) Icons.Rounded.FlashOn else Icons.Rounded.FlashOff,
                            contentDescription = if (isTorchOn) "Turn off flash" else "Turn on flash",
                            tint = if (isTorchOn) MaterialTheme.colorScheme.secondary else Color.White
                        )
                    }
                }

                Button(
                    onClick = onReviewClick,
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.secondary,
                        contentColor = MaterialTheme.colorScheme.onSecondary
                    )
                ) {
                    Text(
                        text = "Review ($totalCount)",
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            // Live background OCR status chip
            val ocrComplete = totalCount > 0 && processedCount >= totalCount
            val chipTint = if (ocrComplete) {
                MaterialTheme.colorScheme.primary
            } else {
                Color(0xFFF2F5F7)
            }
            Surface(
                shape = CircleShape,
                color = Color(0x99171C21),
                border = BorderStroke(1.dp, chipTint.copy(alpha = 0.35f))
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = if (ocrComplete) Icons.Rounded.CheckCircle else Icons.Rounded.HourglassTop,
                        contentDescription = null,
                        tint = chipTint,
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "$processedCount/$totalCount OCR done",
                        style = MaterialTheme.typography.labelMedium,
                        color = chipTint
                    )
                }
            }

            if (isDropdownMode) {
                Surface(
                    shape = CircleShape,
                    color = Color(0xCC172638),
                    border = BorderStroke(1.dp, DuplicateSlateBlue.copy(alpha = 0.7f))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ArrowDropDownCircle,
                            contentDescription = null,
                            tint = DuplicateSlateBlue,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = "Dropdown Mode",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = DuplicateSlateBlue
                        )
                    }
                }
            } else {
                // Auto / Manual capture mode toggle pill chip
                Surface(
                    onClick = onToggleAutoCapture,
                    shape = CircleShape,
                    color = if (autoCaptureEnabled) Color(0xCC123022) else Color(0x99171C21),
                    border = BorderStroke(
                        1.dp,
                        if (autoCaptureEnabled) EmeraldAccent.copy(alpha = 0.7f) else Color(0x66D5DCE2)
                    )
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(
                            imageVector = if (autoCaptureEnabled) Icons.Rounded.AutoAwesome else Icons.Rounded.TouchApp,
                            contentDescription = null,
                            tint = if (autoCaptureEnabled) EmeraldAccent else Color(0xFFD5DCE2),
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = if (autoCaptureEnabled) "Auto" else "Manual",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = if (autoCaptureEnabled) Color(0xFFA6F5C4) else Color(0xFFD5DCE2)
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Top-center live alignment guidance pill (or break/dropdown instruction pill)
        val pillColor = when {
            isDropdownMode -> DuplicateSlateBlue
            capturedBanner?.phase == CaptureBreakPhase.EDIT_WINDOW -> EmeraldAccent
            capturedBanner?.phase == CaptureBreakPhase.NEXT_COUNTDOWN -> DuplicateSlateBlue
            else -> alignmentStatusColor(guidance?.status)
        }
        val guidanceText = when {
            isDropdownMode -> "Open 1 Moodle dropdown & tap shutter"
            capturedBanner?.phase == CaptureBreakPhase.EDIT_WINDOW ->
                "Captured Q#${capturedBanner.questionNumber} · Tap preview to crop (${capturedBanner.secondsRemaining}s)"
            capturedBanner?.phase == CaptureBreakPhase.NEXT_COUNTDOWN ->
                "Scanner paused · Next capture in ${capturedBanner.secondsRemaining}s"
            guidance?.status == AlignmentStatus.DUPLICATE ->
                guidance.message.ifBlank { "Already captured · Move to next question" }
            guidance != null -> guidance.message
            autoCaptureEnabled -> "Point camera at Moodle question box"
            else -> "Align question inside frame"
        }
        Surface(
            shape = CircleShape,
            color = Color(0xCC11161B),
            border = BorderStroke(1.dp, pillColor.copy(alpha = 0.65f)),
            modifier = Modifier
                .align(Alignment.CenterHorizontally)
                .padding(horizontal = 8.dp)
        ) {
            Row(
                modifier = Modifier.padding(
                    start = 14.dp,
                    end = if (isDropdownMode) 6.dp else 14.dp,
                    top = 6.dp,
                    bottom = 6.dp
                ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(pillColor)
                )
                Text(
                    text = guidanceText,
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (isDropdownMode) {
                    TextButton(
                        onClick = onCancelDropdown,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                        modifier = Modifier.height(28.dp)
                    ) {
                        Text(
                            text = "Cancel",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = DuplicateSlateBlue
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CountdownBadge(
    secondsRemaining: Int,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = CircleShape,
        color = Color(0xE00C1F17),
        border = BorderStroke(1.5.dp, EmeraldAccent.copy(alpha = 0.85f)),
        shadowElevation = 6.dp,
        modifier = modifier
    ) {
        Row(
            modifier = Modifier.padding(start = 6.dp, end = 16.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(EmeraldAccent),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = secondsRemaining.toString(),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.ExtraBold,
                    color = Color(0xFF072114)
                )
            }
            Text(
                text = "Screen aligned · Capturing in $secondsRemaining",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = Color(0xFFD6FCE5)
            )
        }
    }
}

@Composable
private fun InCameraDropdownPromptCard(
    page: QuestionPage,
    onScanDropdown: () -> Unit,
    onSkip: () -> Unit,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = Color(0xF2121A24)),
        border = BorderStroke(1.5.dp, DuplicateSlateBlue.copy(alpha = 0.75f)),
        elevation = CardDefaults.cardElevation(defaultElevation = 10.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    shape = CircleShape,
                    color = DuplicateSlateBlue.copy(alpha = 0.18f),
                    modifier = Modifier.size(40.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.ArrowDropDownCircle,
                            contentDescription = null,
                            tint = DuplicateSlateBlue,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Dropdown detected on Q#${page.questionNumber}",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "Open 1 Moodle dropdown on screen and scan its choices now.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFFD0DCE8)
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = onSkip,
                    shape = CircleShape,
                    border = BorderStroke(1.dp, Color(0x66D5DCE2)),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = "Skip",
                        color = Color(0xFFD5DCE2),
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Button(
                    onClick = onScanDropdown,
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = DuplicateSlateBlue,
                        contentColor = Color(0xFF091624)
                    ),
                    modifier = Modifier.weight(1.4f)
                ) {
                    Text(
                        text = "Scan Dropdown",
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

@Composable
private fun CaptureBottomOverlay(
    isBusy: Boolean,
    isShutterDisabled: Boolean,
    isReplacing: Boolean,
    isDropdownMode: Boolean,
    autoCaptureEnabled: Boolean,
    guidance: FrameGuidance?,
    blurOrDupWarning: String?,
    capturedBanner: CapturedBanner?,
    latestPageThumbPath: String?,
    totalCount: Int,
    onDismissWarning: () -> Unit,
    onUndoLastCapture: () -> Unit,
    onEditCaptured: () -> Unit,
    onSkipBreak: () -> Unit,
    onReviewClick: () -> Unit,
    onCaptureClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        Color.Transparent,
                        Color(0xAA0B0E11),
                        Color(0xE60B0E11)
                    )
                )
            )
            .navigationBarsPadding()
            .padding(
                top = if (isLandscape) 10.dp else 18.dp,
                bottom = if (isLandscape) 12.dp else 20.dp
            ),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        AnimatedVisibility(
            visible = blurOrDupWarning != null,
            enter = fadeIn() + slideInVertically { it / 2 },
            exit = fadeOut() + slideOutVertically { it / 2 }
        ) {
            if (blurOrDupWarning != null) {
                CaptureQualityWarningCard(
                    message = blurOrDupWarning,
                    onDismiss = onDismissWarning,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .padding(bottom = 12.dp)
                )
            }
        }

        AnimatedVisibility(
            visible = capturedBanner != null,
            enter = fadeIn() + slideInVertically { it / 2 },
            exit = fadeOut() + slideOutVertically { it / 2 }
        ) {
            if (capturedBanner != null) {
                CapturedBreakCard(
                    banner = capturedBanner,
                    onEditCaptured = onEditCaptured,
                    onSkipBreak = onSkipBreak,
                    onUndoLastCapture = onUndoLastCapture,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .padding(bottom = 12.dp)
                )
            }
        }

        val hintText = when {
            isDropdownMode -> "Open 1 Moodle dropdown on screen and tap shutter"
            isReplacing -> "Retake question photo"
            capturedBanner?.phase == CaptureBreakPhase.EDIT_WINDOW ->
                "Tap the captured preview above within ${capturedBanner.secondsRemaining}s to crop or edit"
            capturedBanner?.phase == CaptureBreakPhase.NEXT_COUNTDOWN ->
                "Next auto-capture in ${capturedBanner.secondsRemaining}s (10s break) · Tap Scan Now to skip"
            autoCaptureEnabled -> "Auto-capture active · or tap shutter anytime"
            else -> "Manual mode · Tap shutter to crop & save"
        }
        Text(
            text = hintText,
            style = MaterialTheme.typography.bodySmall,
            color = Color(0xFFD5DCE2),
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 20.dp)
        )

        Spacer(modifier = Modifier.height(if (isLandscape) 8.dp else 12.dp))

        // Adobe Scan-style 3-slot bottom bar: thumbnail stack | 68dp shutter ring | Done/Review pill
        val lockProgress = if (isDropdownMode) 0f else (guidance?.stabilityProgress ?: 0f).coerceIn(0f, 1f)
        val ringColor = when (guidance?.status) {
            AlignmentStatus.ALIGNING, AlignmentStatus.LOCKED -> EmeraldAccent
            AlignmentStatus.TOO_FAR, AlignmentStatus.OFF_CENTER, AlignmentStatus.BLURRY -> TangerineAccent
            AlignmentStatus.DUPLICATE -> DuplicateSlateBlue
            else -> Color.White.copy(alpha = 0.4f)
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.CenterStart
            ) {
                CaptureThumbnailStack(
                    thumbPath = latestPageThumbPath,
                    totalCount = totalCount,
                    onClick = onReviewClick
                )
            }

            Box(
                modifier = Modifier.size(78.dp),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(
                    progress = { lockProgress },
                    modifier = Modifier.fillMaxSize(),
                    color = ringColor,
                    trackColor = Color.White.copy(alpha = 0.22f),
                    strokeWidth = 3.5.dp,
                    strokeCap = StrokeCap.Round
                )

                Box(
                    modifier = Modifier
                        .size(68.dp)
                        .clip(CircleShape)
                        .border(2.5.dp, Color.White, CircleShape)
                        .padding(5.dp)
                        .clip(CircleShape)
                        .background(if (isShutterDisabled) Color(0xFF4F5963) else Color.White)
                        .clickable(enabled = !isShutterDisabled, onClick = onCaptureClick),
                    contentAlignment = Alignment.Center
                ) {
                    if (isBusy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(24.dp),
                            color = MaterialTheme.colorScheme.primary,
                            strokeWidth = 3.dp
                        )
                    }
                }
            }

            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.CenterEnd
            ) {
                Surface(
                    onClick = onReviewClick,
                    shape = CircleShape,
                    color = if (totalCount > 0) MaterialTheme.colorScheme.primary else Color(0x66171C21),
                    border = BorderStroke(
                        1.dp,
                        if (totalCount > 0) Color.Transparent else Color(0x66D5DCE2)
                    )
                ) {
                    Text(
                        text = if (totalCount > 0) "Done ($totalCount)" else "Review",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = if (totalCount > 0) MaterialTheme.colorScheme.onPrimary else Color.White,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun CaptureThumbnailStack(
    thumbPath: String?,
    totalCount: Int,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(54.dp)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.BottomStart
    ) {
        if (totalCount > 1) {
            Box(
                modifier = Modifier
                    .padding(start = 5.dp, bottom = 5.dp)
                    .size(46.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0x55FFFFFF))
                    .border(1.dp, Color(0x66FFFFFF), RoundedCornerShape(10.dp))
            )
        }
        Box(
            modifier = Modifier
                .size(46.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(Color(0x66171C21))
                .border(1.5.dp, Color(0xAAFFFFFF), RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center
        ) {
            if (thumbPath != null) {
                AsyncImage(
                    model = File(thumbPath),
                    contentDescription = "Latest scanned question",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
        if (totalCount > 0) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.align(Alignment.TopEnd)
            ) {
                Text(
                    text = totalCount.toString(),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                )
            }
        }
    }
}

@Composable
private fun CapturedBreakCard(
    banner: CapturedBanner,
    onEditCaptured: () -> Unit,
    onSkipBreak: () -> Unit,
    onUndoLastCapture: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isEditWindow = banner.phase == CaptureBreakPhase.EDIT_WINDOW
    val isNextCountdown = banner.phase == CaptureBreakPhase.NEXT_COUNTDOWN
    val borderAccent = if (isNextCountdown) DuplicateSlateBlue else EmeraldAccent
    val containerColor = if (isNextCountdown) Color(0xEB101B27) else Color(0xEB102219)

    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = containerColor),
        border = BorderStroke(1.5.dp, borderAccent.copy(alpha = 0.82f)),
        elevation = CardDefaults.cardElevation(defaultElevation = 8.dp),
        modifier = modifier.then(
            if (isEditWindow && banner.previewImagePath != null) {
                Modifier.clickable(onClick = onEditCaptured)
            } else {
                Modifier
            }
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            when {
                isEditWindow && banner.previewImagePath != null -> {
                    Box(
                        modifier = Modifier
                            .size(width = 48.dp, height = 62.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .border(1.5.dp, EmeraldAccent, RoundedCornerShape(10.dp))
                            .background(Color(0xFF171C21))
                    ) {
                        AsyncImage(
                            model = File(banner.previewImagePath),
                            contentDescription = "Captured question preview",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
                isNextCountdown -> {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(DuplicateSlateBlue),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = banner.secondsRemaining.toString(),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.ExtraBold,
                            color = Color(0xFF071522)
                        )
                    }
                }
                else -> {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = null,
                        tint = EmeraldAccent,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = banner.title,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = banner.subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (isNextCountdown) Color(0xFFBBD8F5) else Color(0xFFA6F5C4),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (isEditWindow && banner.previewImagePath != null) {
                Surface(
                    onClick = onEditCaptured,
                    shape = CircleShape,
                    color = EmeraldAccent
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CropFree,
                            contentDescription = null,
                            tint = Color(0xFF072114),
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = "Crop",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF072114)
                        )
                    }
                }
            } else if (isNextCountdown) {
                TextButton(
                    onClick = onSkipBreak,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = "Scan Now",
                        color = DuplicateSlateBlue,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            if (banner.canUndo) {
                TextButton(
                    onClick = onUndoLastCapture,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = "Undo",
                        color = if (isNextCountdown) Color(0xFFD5DCE2) else EmeraldAccent,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

@Composable
private fun CaptureQualityWarningCard(
    message: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer
        ),
        border = BorderStroke(1.5.dp, WarningBorderRed),
        elevation = CardDefaults.cardElevation(defaultElevation = 6.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.WarningAmber,
                contentDescription = null,
                tint = WarningBorderRed,
                modifier = Modifier.size(22.dp)
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.weight(1f)
            )
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.size(28.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Dismiss warning",
                    tint = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
private fun FramingGuideOverlay(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val left = size.width * 0.09f
        val right = size.width * 0.91f
        val top = size.height * 0.19f
        val bottom = size.height * 0.78f
        val cornerLen = 28.dp.toPx()
        val stroke = 2.dp.toPx()
        val guideColor = Color(0x883ECF7A)

        // Subtle inner rule lines
        val guideBoxStroke = Color(0x28FFFFFF)
        drawRect(
            color = guideBoxStroke,
            topLeft = Offset(left, top),
            size = Size(right - left, bottom - top),
            style = Stroke(width = 1.dp.toPx())
        )

        // Top-left bracket
        drawLine(guideColor, Offset(left, top), Offset(left + cornerLen, top), stroke, StrokeCap.Round)
        drawLine(guideColor, Offset(left, top), Offset(left, top + cornerLen), stroke, StrokeCap.Round)
        // Top-right bracket
        drawLine(guideColor, Offset(right, top), Offset(right - cornerLen, top), stroke, StrokeCap.Round)
        drawLine(guideColor, Offset(right, top), Offset(right, top + cornerLen), stroke, StrokeCap.Round)
        // Bottom-right bracket
        drawLine(guideColor, Offset(right, bottom), Offset(right - cornerLen, bottom), stroke, StrokeCap.Round)
        drawLine(guideColor, Offset(right, bottom), Offset(right, bottom - cornerLen), stroke, StrokeCap.Round)
        // Bottom-left bracket
        drawLine(guideColor, Offset(left, bottom), Offset(left + cornerLen, bottom), stroke, StrokeCap.Round)
        drawLine(guideColor, Offset(left, bottom), Offset(left, bottom - cornerLen), stroke, StrokeCap.Round)
    }
}

@Composable
private fun CameraPermissionPrompt(
    onGrantClick: () -> Unit,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier
            .fillMaxWidth()
            .padding(24.dp),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Column(
            modifier = Modifier.padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier.size(64.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.CameraAlt,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(32.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            Text(
                text = "Camera Access Required",
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = "PaperTrail needs camera permission to photograph question pages for offline OCR and PDF compilation.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(20.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedButton(
                    onClick = onBackClick,
                    shape = CircleShape,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Back")
                }
                Button(
                    onClick = onGrantClick,
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    ),
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Allow Camera")
                }
            }
        }
    }
}

private val EmeraldAccent = Color(0xFF3ECF7A)
private val TangerineAccent = Color(0xFFFF7A2F)
private val DuplicateSlateBlue = Color(0xFF64B5F6)
private val WarningBorderRed = Color(0xFFD93838)
