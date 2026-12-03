package com.resyst.qscan.ui.screens.library

import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.resyst.qscan.data.local.storage.DownloadsPdfExporter
import com.resyst.qscan.domain.model.GeneratedPdf
import com.resyst.qscan.domain.model.Project
import com.resyst.qscan.domain.repository.QScanRepository
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * ViewModel for the Library screen, managing exported PDFs, scan session drafts,
 * deletion, and Android share/view Intents.
 */
class LibraryViewModel(
    private val repository: QScanRepository,
    private val downloadsExporter: DownloadsPdfExporter
) : ViewModel() {

    val pdfs: StateFlow<List<GeneratedPdf>> = repository.observeGeneratedPdfs()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = emptyList()
        )

    val draftProjects: StateFlow<List<Project>> = repository.observeProjects()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = emptyList()
        )

    /** Deletes a generated PDF record and its backing files. */
    fun deletePdf(pdfId: String) {
        viewModelScope.launch {
            repository.deleteGeneratedPdf(pdfId)
        }
    }

    /** Deletes a scan session draft, its question pages, and its working photo assets. */
    fun deleteProject(projectId: String) {
        viewModelScope.launch {
            repository.deleteProject(projectId)
        }
    }

    /** Builds an [Intent.ACTION_SEND] for sharing [pdf] via FileProvider or MediaStore URI. */
    fun buildShareIntent(pdf: GeneratedPdf): Intent {
        val uri = downloadsExporter.getShareUri(pdf)
        return Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, pdf.title)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    /** Builds an [Intent.ACTION_VIEW] for opening [pdf] in an external PDF reader. */
    fun buildViewIntent(pdf: GeneratedPdf): Intent {
        val uri = downloadsExporter.getShareUri(pdf)
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/pdf")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}
