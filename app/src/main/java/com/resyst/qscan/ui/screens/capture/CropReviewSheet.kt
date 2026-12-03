package com.resyst.qscan.ui.screens.capture

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Contrast
import androidx.compose.material.icons.rounded.CropFree
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.resyst.qscan.domain.model.CropQuad
import com.resyst.qscan.domain.model.RelightFilter
import com.resyst.qscan.ui.components.CropOverlayCanvas

/**
 * Adobe Scan-style crop and relight review sheet displayed over the capture screen
 * immediately after a photo is taken.
 */
@Composable
fun CropReviewSheet(
    pending: PendingCapture,
    questionNumber: Int,
    onQuadChange: (CropQuad) -> Unit,
    onFilterChange: (RelightFilter) -> Unit,
    onRetake: () -> Unit,
    onConfirmNext: () -> Unit,
    onConfirmFinish: () -> Unit,
    modifier: Modifier = Modifier
) {
    val previewFilter = remember(pending.filter) {
        buildPreviewColorFilter(pending.filter)
    }

    Surface(
        modifier = modifier
            .fillMaxSize()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {}
            ),
        color = Color(0xFF0B0E11)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            // Top bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Question #$questionNumber",
                        style = MaterialTheme.typography.titleMedium,
                        color = Color(0xFFF2F5F7),
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "Drag corners to frame the question",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFF9BA6B2),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                IconButton(onClick = { onQuadChange(CropQuad.FULL) }) {
                    Icon(
                        imageVector = Icons.Rounded.CropFree,
                        contentDescription = "Reset crop to full frame",
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            }

            // Aspect-matched preview image + interactive perspective crop quad
            BoxWithConstraints(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center
            ) {
                val bitmap = pending.previewBitmap
                if (!bitmap.isRecycled) {
                    val containerRatio = if (maxHeight > 0.dp) maxWidth / maxHeight else 1f
                    val bitmapRatio = (bitmap.width.toFloat() / bitmap.height.coerceAtLeast(1).toFloat())
                        .coerceIn(0.2f, 5f)
                    val frameModifier = if (bitmapRatio > containerRatio) {
                        Modifier
                            .fillMaxWidth()
                            .aspectRatio(bitmapRatio)
                    } else {
                        Modifier
                            .fillMaxHeight()
                            .aspectRatio(bitmapRatio)
                    }
                    val imageBitmap = remember(pending.pageId, bitmap) {
                        bitmap.asImageBitmap()
                    }

                    Box(
                        modifier = frameModifier.clip(RoundedCornerShape(12.dp))
                    ) {
                        Image(
                            bitmap = imageBitmap,
                            contentDescription = "Captured question preview",
                            contentScale = ContentScale.FillBounds,
                            colorFilter = previewFilter,
                            modifier = Modifier.fillMaxSize()
                        )
                        CropOverlayCanvas(
                            quad = pending.cropQuad,
                            onQuadChange = onQuadChange,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
            }

            // Filter selection row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically
            ) {
                RelightFilterChip(
                    label = "Crisp",
                    icon = Icons.Rounded.AutoAwesome,
                    selected = pending.filter == RelightFilter.DOCUMENT_CRISP,
                    onClick = { onFilterChange(RelightFilter.DOCUMENT_CRISP) }
                )
                RelightFilterChip(
                    label = "B&W",
                    icon = Icons.Rounded.Contrast,
                    selected = pending.filter == RelightFilter.HIGH_CONTRAST_BW,
                    onClick = { onFilterChange(RelightFilter.HIGH_CONTRAST_BW) }
                )
                RelightFilterChip(
                    label = "Original",
                    icon = Icons.Rounded.Image,
                    selected = pending.filter == RelightFilter.ORIGINAL,
                    onClick = { onFilterChange(RelightFilter.ORIGINAL) }
                )
            }

            // Bottom action row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = onRetake,
                    shape = CircleShape,
                    border = BorderStroke(1.dp, Color(0xFF3A4450)),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = Color(0xFFF2F5F7)
                    ),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                    modifier = Modifier.weight(0.9f)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Retake",
                        maxLines = 1,
                        softWrap = false,
                        style = MaterialTheme.typography.labelLarge
                    )
                }

                Button(
                    onClick = onConfirmNext,
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    ),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                    modifier = Modifier.weight(1.1f)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "OK · Next",
                        maxLines = 1,
                        softWrap = false,
                        style = MaterialTheme.typography.labelLarge
                    )
                }

                Button(
                    onClick = onConfirmFinish,
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.secondary,
                        contentColor = MaterialTheme.colorScheme.onSecondary
                    ),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DoneAll,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Finish",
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
private fun RelightFilterChip(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    selected: Boolean,
    onClick: () -> Unit
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        shape = CircleShape,
        leadingIcon = {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(16.dp)
            )
        },
        label = {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                softWrap = false
            )
        },
        colors = FilterChipDefaults.filterChipColors(
            containerColor = Color(0xFF171C21),
            labelColor = Color(0xFF9BA6B2),
            iconColor = Color(0xFF9BA6B2),
            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
            selectedLeadingIconColor = MaterialTheme.colorScheme.primary
        ),
        border = FilterChipDefaults.filterChipBorder(
            enabled = true,
            selected = selected,
            borderColor = Color(0xFF2D3640),
            selectedBorderColor = MaterialTheme.colorScheme.primary
        )
    )
}

private fun buildPreviewColorFilter(filter: RelightFilter): ColorFilter? = when (filter) {
    RelightFilter.ORIGINAL -> null
    RelightFilter.DOCUMENT_CRISP -> {
        val contrast = 1.18f
        val brightness = 10f
        val translate = (-0.5f * contrast + 0.5f) * 255f + brightness
        ColorFilter.colorMatrix(
            ColorMatrix(
                floatArrayOf(
                    contrast, 0f, 0f, 0f, translate,
                    0f, contrast, 0f, 0f, translate,
                    0f, 0f, contrast, 0f, translate,
                    0f, 0f, 0f, 1f, 0f
                )
            )
        )
    }
    RelightFilter.HIGH_CONTRAST_BW -> {
        val matrix = ColorMatrix().apply { setToSaturation(0f) }
        val contrast = 1.55f
        val translate = (-0.5f * contrast + 0.5f) * 255f
        val contrastMatrix = ColorMatrix(
            floatArrayOf(
                contrast, 0f, 0f, 0f, translate,
                0f, contrast, 0f, 0f, translate,
                0f, 0f, contrast, 0f, translate,
                0f, 0f, 0f, 1f, 0f
            )
        )
        matrix.timesAssign(contrastMatrix)
        ColorFilter.colorMatrix(matrix)
    }
}
