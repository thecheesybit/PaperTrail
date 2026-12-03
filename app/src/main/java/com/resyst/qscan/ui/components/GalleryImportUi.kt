package com.resyst.qscan.ui.components

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.resyst.qscan.data.imaging.GalleryImporter
import com.resyst.qscan.data.imaging.ImportProgress
import com.resyst.qscan.data.imaging.ImportSummary
import com.resyst.qscan.data.imaging.formatBytes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** UI state of a gallery import. */
sealed interface GalleryImportState {
    data object Idle : GalleryImportState
    data class Running(val progress: ImportProgress) : GalleryImportState
    data class Done(val summary: ImportSummary) : GalleryImportState
}

/** Runs [GalleryImporter] in a ViewModel scope and exposes its state; one import at a time. */
class GalleryImportRunner(
    private val importer: GalleryImporter,
    private val scope: CoroutineScope
) {
    private val _state = MutableStateFlow<GalleryImportState>(GalleryImportState.Idle)
    val state: StateFlow<GalleryImportState> = _state.asStateFlow()

    val isRunning: Boolean get() = _state.value is GalleryImportState.Running

    /** Imports [uris] in order; [onFinished] runs on the scope's dispatcher with the summary. */
    fun start(
        projectId: String,
        uris: List<Uri>,
        replacePageId: String? = null,
        dedupEnabled: Boolean,
        onFinished: (ImportSummary) -> Unit = {}
    ) {
        if (uris.isEmpty() || isRunning) return
        val capped = uris.take(GalleryImporter.MAX_ITEMS)
        _state.value = GalleryImportState.Running(ImportProgress(0, capped.size, 0L, 0L))
        scope.launch {
            val summary = try {
                importer.import(projectId, capped, replacePageId, dedupEnabled) { progress ->
                    _state.value = GalleryImportState.Running(progress)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                ImportSummary(0, 0, capped.size, 0L, 0L)
            }
            _state.value = GalleryImportState.Done(summary)
            onFinished(summary)
        }
    }

    fun dismiss() {
        if (_state.value is GalleryImportState.Done) _state.value = GalleryImportState.Idle
    }
}

fun ImportProgress.toMessage(): String {
    val head = "Importing ${index.coerceAtLeast(1)} of $total"
    return if (originalBytes > 0) {
        "$head · ${formatBytes(originalBytes)} → ${formatBytes(compressedBytes)}"
    } else {
        head
    }
}

fun ImportSummary.toMessage(): String {
    val parts = mutableListOf<String>()
    val pageWord = if (imported == 1) "page" else "pages"
    parts += if (totalOriginalBytes > 0) {
        "Imported $imported $pageWord · ${formatBytes(totalOriginalBytes)} → ${formatBytes(totalCompressedBytes)}"
    } else {
        "Imported $imported $pageWord"
    }
    if (skippedDuplicates > 0) parts += "$skippedDuplicates duplicate${if (skippedDuplicates == 1) "" else "s"} skipped"
    if (failed > 0) parts += "$failed failed"
    return parts.joinToString(" · ")
}

/** Shows import progress or the final result banner; renders nothing when idle. */
@Composable
fun GalleryImportStatusCard(
    state: GalleryImportState,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    when (state) {
        GalleryImportState.Idle -> Unit
        is GalleryImportState.Running -> Card(
            modifier = modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            elevation = CardDefaults.cardElevation(defaultElevation = 6.dp)
        ) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = state.progress.toMessage(),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                val total = state.progress.total.coerceAtLeast(1)
                LinearProgressIndicator(
                    progress = { (state.progress.index - 1).coerceAtLeast(0).toFloat() / total },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
        is GalleryImportState.Done -> Card(
            modifier = modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
            elevation = CardDefaults.cardElevation(defaultElevation = 6.dp)
        ) {
            Row(
                Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp)
                )
                Text(
                    text = state.summary.toMessage(),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = onDismiss, modifier = Modifier.size(28.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Dismiss",
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}
