package com.resyst.qscan.ui.screens.project

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.ArrowDropDownCircle
import androidx.compose.material.icons.rounded.BlurOn
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import coil.compose.AsyncImage
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import com.resyst.qscan.data.imaging.GalleryImporter
import com.resyst.qscan.di.AppContainer
import com.resyst.qscan.ui.components.GalleryImportState
import com.resyst.qscan.ui.components.GalleryImportStatusCard
import com.resyst.qscan.domain.model.ProcessingMode
import com.resyst.qscan.domain.model.QuestionPage
import com.resyst.qscan.domain.model.QuestionType
import java.io.File

/**
 * Multi-page project review screen displaying captured question cards in an adaptive grid,
 * live background OCR progress, an inspect/edit bottom sheet, and PDF compilation CTA.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProjectReviewScreen(
    projectId: String,
    container: AppContainer,
    isTablet: Boolean,
    onCaptureMore: (projectId: String) -> Unit,
    onRetakePage: (projectId: String, pageId: String) -> Unit,
    onCaptureDropdown: (projectId: String, pageId: String) -> Unit,
    onPdfGenerated: () -> Unit,
    onBack: () -> Unit
) {
    val viewModel: ProjectReviewViewModel = viewModel(
        key = "project_review_$projectId",
        factory = viewModelFactory {
            initializer {
                ProjectReviewViewModel(
                    projectId = projectId,
                    repository = container.repository,
                    galleryImporter = container.createGalleryImporter()
                )
            }
        }
    )

    val project by viewModel.project.collectAsStateWithLifecycle()
    val pages by viewModel.pages.collectAsStateWithLifecycle()
    val isGenerating by viewModel.isGenerating.collectAsStateWithLifecycle()
    val errorMessage by viewModel.errorMessage.collectAsStateWithLifecycle()
    val galleryImportState by viewModel.galleryImportState.collectAsStateWithLifecycle()

    val galleryLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(GalleryImporter.MAX_ITEMS)
    ) { uris ->
        if (uris.isNotEmpty()) viewModel.importFromGallery(uris)
    }
    val launchGalleryPicker: () -> Unit = {
        galleryLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    }
    val isImporting = galleryImportState is GalleryImportState.Running

    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(errorMessage) {
        val message = errorMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(message)
        viewModel.clearError()
    }

    var inspectingPageId by remember { mutableStateOf<String?>(null) }
    val inspectingPage = pages.firstOrNull { it.id == inspectingPageId }

    val pendingCount = pages.count {
        it.mode == ProcessingMode.PENDING || it.mode == ProcessingMode.PROCESSING
    }
    val processedCount = pages.size - pendingCount
    val failedCount = pages.count { it.mode == ProcessingMode.FAILED }

    // null = no dialog; otherwise the page id to re-run, or ALL_PAGES_TARGET for the whole project.
    var reprocessConfirmTarget by remember { mutableStateOf<String?>(null) }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            Column {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface,
                        titleContentColor = MaterialTheme.colorScheme.onSurface
                    ),
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = "Back"
                            )
                        }
                    },
                    title = {
                        Column {
                            Text(
                                text = project?.name ?: "Scan Project",
                                style = MaterialTheme.typography.titleLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${pages.size} questions",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    },
                    actions = {
                        if (pendingCount > 0) {
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.secondary.copy(alpha = 0.14f),
                                border = BorderStroke(
                                    1.dp,
                                    MaterialTheme.colorScheme.secondary.copy(alpha = 0.35f)
                                ),
                                modifier = Modifier.padding(end = 12.dp)
                            ) {
                                Text(
                                    text = "OCR $processedCount/${pages.size}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.secondary,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                )
                            }
                        }
                        if (failedCount > 0 && pendingCount == 0) {
                            TextButton(onClick = { viewModel.retryFailedPages() }) {
                                Text("Retry failed ($failedCount)", maxLines = 1, softWrap = false)
                            }
                        }
                        if (pages.isNotEmpty() && pendingCount == 0) {
                            IconButton(onClick = { reprocessConfirmTarget = ALL_PAGES_TARGET }) {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = "Re-run OCR"
                                )
                            }
                        }
                    }
                )
                if (pendingCount > 0) {
                    val progress = if (pages.isNotEmpty()) {
                        processedCount.toFloat() / pages.size.toFloat()
                    } else {
                        0f
                    }
                    LinearProgressIndicator(
                        progress = { progress.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.surfaceVariant
                    )
                }
            }
        },
        bottomBar = {
            Column {
                GalleryImportStatusCard(
                    state = galleryImportState,
                    onDismiss = viewModel::dismissGalleryImport,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                )
                ProjectReviewBottomBar(
                    canGenerate = pages.isNotEmpty() && !isGenerating,
                    isGenerating = isGenerating,
                    pendingCount = pendingCount,
                    isImporting = isImporting,
                    onAddQuestion = { onCaptureMore(projectId) },
                    onAddFromGallery = launchGalleryPicker,
                    onGeneratePdf = { viewModel.generatePdf(onPdfGenerated) }
                )
            }
        }
    ) { innerPadding ->
        if (pages.isEmpty()) {
            EmptyProjectPagesState(
                onAddQuestion = { onCaptureMore(projectId) },
                onAddFromGallery = launchGalleryPicker,
                isImporting = isImporting,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            )
        } else {
            val columns = if (isTablet) {
                GridCells.Adaptive(minSize = 300.dp)
            } else {
                GridCells.Fixed(1)
            }

            LazyVerticalGrid(
                columns = columns,
                contentPadding = PaddingValues(16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                items(
                    items = pages,
                    key = { it.id }
                ) { page ->
                    QuestionPageCard(
                        page = page,
                        onClick = { inspectingPageId = page.id },
                        onCaptureDropdown = { onCaptureDropdown(projectId, page.id) }
                    )
                }
            }
        }
    }

    reprocessConfirmTarget?.let { target ->
        ReprocessConfirmDialog(
            allPages = target == ALL_PAGES_TARGET,
            onConfirm = {
                reprocessConfirmTarget = null
                if (target == ALL_PAGES_TARGET) viewModel.reprocessAllPages() else viewModel.reprocessPage(target)
            },
            onDismiss = { reprocessConfirmTarget = null }
        )
    }

    if (inspectingPage != null) {
        PageInspectEditSheet(
            page = inspectingPage,
            onDismiss = { inspectingPageId = null },
            onSave = { questionText, options, overrideMode ->
                viewModel.updatePage(
                    pageId = inspectingPage.id,
                    questionText = questionText,
                    options = options,
                    overrideMode = overrideMode
                )
                inspectingPageId = null
            },
            onReprocess = {
                reprocessConfirmTarget = inspectingPage.id
                inspectingPageId = null
            },
            onRetakePhoto = {
                val targetId = inspectingPage.id
                inspectingPageId = null
                onRetakePage(projectId, targetId)
            },
            onCaptureDropdown = {
                val targetId = inspectingPage.id
                inspectingPageId = null
                onCaptureDropdown(projectId, targetId)
            },
            onDelete = {
                val targetId = inspectingPage.id
                inspectingPageId = null
                viewModel.deletePage(targetId)
            }
        )
    }
}

@Composable
private fun ReprocessConfirmDialog(
    allPages: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (allPages) "Re-run OCR for all pages?" else "Re-run OCR?") },
        text = {
            Text(
                "The OCR text and options will be replaced with a fresh scan" +
                    (if (allPages) " for every page" else "") +
                    ". Text you edited by hand will be lost."
            )
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text("Re-run OCR") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

private const val ALL_PAGES_TARGET = "__all__"

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QuestionPageCard(
    page: QuestionPage,
    onClick: () -> Unit,
    onCaptureDropdown: () -> Unit
) {
    val effectiveMode = page.userOverrideMode ?: page.mode
    val (modeLabel, modeColor) = modeBadgeStyle(effectiveMode)
    val thumbPath = page.enhancedImagePath?.takeIf { it.isNotBlank() }
        ?: page.rawImagePath.takeIf { it.isNotBlank() }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top
            ) {
                PageThumbnail(
                    imagePath = thumbPath,
                    modifier = Modifier
                        .size(width = 76.dp, height = 96.dp)
                        .clip(RoundedCornerShape(12.dp))
                )

                Spacer(modifier = Modifier.width(12.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Question ${page.questionNumber}",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        PageBadgePill(
                            label = modeLabel,
                            color = modeColor
                        )
                    }

                    Spacer(modifier = Modifier.height(6.dp))

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        questionTypeBadgeLabel(page.questionType)?.let { typeLabel ->
                            val typeColor = if (page.questionType == QuestionType.MATCHING_DROPDOWN) {
                                MaterialTheme.colorScheme.secondary
                            } else {
                                MaterialTheme.colorScheme.primary
                            }
                            PageBadgePill(
                                label = typeLabel,
                                color = typeColor
                            )
                        }
                        if (page.isBlurry) {
                            PageBadgePill(
                                label = "Blurry",
                                color = MaterialTheme.colorScheme.error,
                                leadingIcon = Icons.Rounded.BlurOn
                            )
                        }
                        if (page.dropdownOptions.isNotEmpty()) {
                            PageBadgePill(
                                label = "${page.dropdownOptions.size} choices",
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))

                    val previewText = when {
                        page.extractedQuestion.isNotBlank() -> page.extractedQuestion
                        page.mode == ProcessingMode.PENDING || page.mode == ProcessingMode.PROCESSING ->
                            "Extracting text in background..."
                        else -> page.decisionReason.ifBlank { "Image fallback ready" }
                    }
                    Text(
                        text = previewText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )

                    Spacer(modifier = Modifier.height(8.dp))

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${page.compressedSizeBytes / 1024} KB",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "${(page.meanConfidence * 100).toInt()}% conf",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (page.meanConfidence >= 0.7f) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                        if (page.extractedOptions.isNotEmpty()) {
                            Text(
                                text = "${page.extractedOptions.size} opts",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            if (page.questionType == QuestionType.MATCHING_DROPDOWN) {
                Spacer(modifier = Modifier.height(10.dp))
                if (page.dropdownOptions.isNotEmpty()) {
                    DropdownOptionsSection(
                        choices = page.dropdownOptions,
                        maxVisible = 4
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                }
                FilledTonalButton(
                    onClick = onCaptureDropdown,
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ArrowDropDownCircle,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Capture Dropdown Choices",
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
    }
}

@Composable
private fun PageBadgePill(
    label: String,
    color: Color,
    leadingIcon: androidx.compose.ui.graphics.vector.ImageVector? = null
) {
    Surface(
        shape = CircleShape,
        color = color.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, color.copy(alpha = 0.35f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if (leadingIcon != null) {
                Icon(
                    imageVector = leadingIcon,
                    contentDescription = null,
                    tint = color,
                    modifier = Modifier.size(12.dp)
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = color,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

@Composable
private fun DropdownOptionsSection(
    choices: List<String>,
    maxVisible: Int? = null
) {
    val visibleChoices = if (maxVisible != null) choices.take(maxVisible) else choices
    val remaining = (choices.size - visibleChoices.size).coerceAtLeast(0)

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = "Dropdown Choices (${choices.size})",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            visibleChoices.forEachIndexed { index, choice ->
                Text(
                    text = "${index + 1}. $choice",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (remaining > 0) {
                Text(
                    text = "+$remaining more",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}

@Composable
private fun PageThumbnail(
    imagePath: String?,
    modifier: Modifier = Modifier
) {
    if (imagePath != null) {
        AsyncImage(
            model = File(imagePath),
            contentDescription = "Question page thumbnail",
            contentScale = ContentScale.Crop,
            modifier = modifier.background(MaterialTheme.colorScheme.surfaceVariant)
        )
    } else {
        Box(
            modifier = modifier.background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.Description,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(28.dp)
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun PageInspectEditSheet(
    page: QuestionPage,
    onDismiss: () -> Unit,
    onSave: (questionText: String, options: List<String>, overrideMode: ProcessingMode?) -> Unit,
    onReprocess: () -> Unit,
    onRetakePhoto: () -> Unit,
    onCaptureDropdown: () -> Unit,
    onDelete: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    // Keyed on the stored content so a finished re-run (or other external update) refreshes the fields.
    val isBusy = page.mode == ProcessingMode.PENDING || page.mode == ProcessingMode.PROCESSING
    var questionText by remember(page.id, page.extractedQuestion) { mutableStateOf(page.extractedQuestion) }
    var optionsText by remember(page.id, page.extractedOptions) {
        mutableStateOf(page.extractedOptions.joinToString("\n"))
    }
    var selectedOverride by remember(page.id, page.userOverrideMode) { mutableStateOf(page.userOverrideMode) }

    val previewPath = page.enhancedImagePath?.takeIf { it.isNotBlank() }
        ?: page.rawImagePath.takeIf { it.isNotBlank() }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp)
        ) {
            Text(
                text = "Question ${page.questionNumber}",
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface
            )

            Spacer(modifier = Modifier.height(6.dp))

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                questionTypeBadgeLabel(page.questionType)?.let { typeLabel ->
                    PageBadgePill(
                        label = typeLabel,
                        color = if (page.questionType == QuestionType.MATCHING_DROPDOWN) {
                            MaterialTheme.colorScheme.secondary
                        } else {
                            MaterialTheme.colorScheme.primary
                        }
                    )
                }
                if (page.isBlurry) {
                    PageBadgePill(
                        label = "Blurry",
                        color = MaterialTheme.colorScheme.error,
                        leadingIcon = Icons.Rounded.BlurOn
                    )
                }
                if (page.dropdownOptions.isNotEmpty()) {
                    PageBadgePill(
                        label = "${page.dropdownOptions.size} choices",
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            if (previewPath != null) {
                AsyncImage(
                    model = File(previewPath),
                    contentDescription = "Question ${page.questionNumber} preview",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(210.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                )
                Spacer(modifier = Modifier.height(14.dp))
            }

            Text(
                text = "Output Mode",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(6.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ModeOverrideChip(
                    label = "Auto",
                    selected = selectedOverride == null,
                    onClick = { selectedOverride = null }
                )
                ModeOverrideChip(
                    label = "Force Text",
                    selected = selectedOverride == ProcessingMode.TEXT_EXTRACTED,
                    onClick = { selectedOverride = ProcessingMode.TEXT_EXTRACTED }
                )
                ModeOverrideChip(
                    label = "Keep Image",
                    selected = selectedOverride == ProcessingMode.IMAGE_FALLBACK,
                    onClick = { selectedOverride = ProcessingMode.IMAGE_FALLBACK }
                )
            }

            Spacer(modifier = Modifier.height(14.dp))

            OutlinedTextField(
                value = questionText,
                onValueChange = { questionText = it },
                enabled = !isBusy,
                label = { Text(if (isBusy) "Question Stem (processing...)" else "Question Stem") },
                minLines = 3,
                maxLines = 8,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(modifier = Modifier.height(12.dp))

            OutlinedTextField(
                value = optionsText,
                onValueChange = { optionsText = it },
                enabled = !isBusy,
                label = { Text("Options (one per line)") },
                placeholder = { Text("A) ...\nB) ...\nC) ...\nD) ...") },
                minLines = 2,
                maxLines = 6,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            )

            if (page.questionType == QuestionType.MATCHING_DROPDOWN) {
                Spacer(modifier = Modifier.height(14.dp))
                if (page.dropdownOptions.isNotEmpty()) {
                    DropdownOptionsSection(choices = page.dropdownOptions)
                } else {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                    ) {
                        Text(
                            text = "No dropdown choices attached yet. Open a Moodle dropdown menu and capture it to include choices in the PDF.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
                FilledTonalButton(
                    onClick = onCaptureDropdown,
                    shape = CircleShape,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ArrowDropDownCircle,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Capture Dropdown Choices", maxLines = 1, softWrap = false)
                }
            }

            Spacer(modifier = Modifier.height(18.dp))

            Button(
                onClick = {
                    val parsedOptions = optionsText
                        .lines()
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
                    onSave(questionText.trim(), parsedOptions, selectedOverride)
                },
                enabled = !isBusy,
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Save", style = MaterialTheme.typography.labelLarge)
            }

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = onReprocess,
                    enabled = !isBusy,
                    shape = CircleShape,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Re-run OCR", maxLines = 1, softWrap = false)
                }

                OutlinedButton(
                    onClick = onRetakePhoto,
                    shape = CircleShape,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CameraAlt,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Retake Photo", maxLines = 1, softWrap = false)
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            OutlinedButton(
                onClick = onDelete,
                shape = CircleShape,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.6f)),
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = MaterialTheme.colorScheme.error
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(
                    imageVector = Icons.Rounded.DeleteOutline,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text("Delete", maxLines = 1, softWrap = false)
            }
        }
    }
}

@Composable
private fun ModeOverrideChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        shape = CircleShape,
        label = {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                softWrap = false
            )
        },
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
        )
    )
}

@Composable
private fun ProjectReviewBottomBar(
    canGenerate: Boolean,
    isGenerating: Boolean,
    pendingCount: Int,
    isImporting: Boolean,
    onAddQuestion: () -> Unit,
    onAddFromGallery: () -> Unit,
    onGeneratePdf: () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 6.dp,
        shadowElevation = 8.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedButton(
                onClick = onAddQuestion,
                shape = CircleShape,
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "Add Question",
                    maxLines = 1,
                    softWrap = false,
                    style = MaterialTheme.typography.labelLarge
                )
            }

            OutlinedButton(
                onClick = onAddFromGallery,
                enabled = !isImporting,
                shape = CircleShape,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.PhotoLibrary,
                    contentDescription = "Add from gallery",
                    modifier = Modifier.size(20.dp)
                )
            }

            Button(
                onClick = onGeneratePdf,
                enabled = canGenerate,
                shape = CircleShape,
                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.secondary,
                    contentColor = MaterialTheme.colorScheme.onSecondary
                ),
                modifier = Modifier.weight(1.1f)
            ) {
                if (isGenerating) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        color = MaterialTheme.colorScheme.onSecondary,
                        strokeWidth = 2.5.dp
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Compiling...",
                        maxLines = 1,
                        softWrap = false,
                        style = MaterialTheme.typography.labelLarge
                    )
                } else if (pendingCount > 0) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.5.dp
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Processing $pendingCount…",
                        maxLines = 1,
                        softWrap = false,
                        style = MaterialTheme.typography.labelLarge
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.PictureAsPdf,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Generate PDF",
                        maxLines = 1,
                        softWrap = false,
                        style = MaterialTheme.typography.labelLarge
                    )
                }
            }
        }
    }
}

@Composable
private fun EmptyProjectPagesState(
    onAddQuestion: () -> Unit,
    onAddFromGallery: () -> Unit,
    isImporting: Boolean,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = "No questions captured yet",
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onBackground,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "Scan question pages to extract text and compile an AI-readable PDF.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(20.dp))
        Button(
            onClick = onAddQuestion,
            shape = CircleShape,
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary
            )
        ) {
            Icon(
                imageVector = Icons.Rounded.CameraAlt,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text("Scan First Question")
        }
        Spacer(modifier = Modifier.height(10.dp))
        OutlinedButton(
            onClick = onAddFromGallery,
            enabled = !isImporting,
            shape = CircleShape
        ) {
            Icon(
                imageVector = Icons.Rounded.PhotoLibrary,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text("Add from gallery")
        }
    }
}

@Composable
private fun modeBadgeStyle(mode: ProcessingMode): Pair<String, Color> = when (mode) {
    ProcessingMode.TEXT_EXTRACTED -> "OCR Text" to MaterialTheme.colorScheme.primary
    ProcessingMode.HYBRID_DIAGRAM -> "Text + Diagram" to MaterialTheme.colorScheme.primary
    ProcessingMode.IMAGE_FALLBACK -> "Image Kept" to MaterialTheme.colorScheme.secondary
    ProcessingMode.PENDING,
    ProcessingMode.PROCESSING -> "Processing" to MaterialTheme.colorScheme.secondary
    ProcessingMode.FAILED -> "Needs Review" to MaterialTheme.colorScheme.error
}

private fun questionTypeBadgeLabel(type: QuestionType): String? = when (type) {
    QuestionType.SINGLE_CHOICE -> "Single Choice"
    QuestionType.MULTI_SELECT -> "Multi-Select"
    QuestionType.TRUE_FALSE -> "True/False"
    QuestionType.SHORT_ANSWER -> "Short Answer"
    QuestionType.MATCHING_DROPDOWN -> "Matching"
    QuestionType.ESSAY_OR_CLOZE -> "Essay / Cloze"
    QuestionType.UNKNOWN -> null
}
