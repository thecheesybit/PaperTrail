package com.resyst.qscan.ui.screens.project

import android.net.Uri
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.resyst.qscan.data.imaging.GalleryImporter
import com.resyst.qscan.domain.model.ProcessingMode
import com.resyst.qscan.domain.model.Project
import com.resyst.qscan.domain.model.QuestionPage
import com.resyst.qscan.domain.repository.QScanRepository
import com.resyst.qscan.ui.components.GalleryImportRunner
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * ViewModel backing the project review screen, page text/mode editing, page deletion,
 * and final PDF compilation.
 */
class ProjectReviewViewModel(
    private val projectId: String,
    private val repository: QScanRepository,
    galleryImporter: GalleryImporter
) : ViewModel() {

    private val importRunner = GalleryImportRunner(galleryImporter, viewModelScope)

    /** Progress / result state of the current gallery import. */
    val galleryImportState = importRunner.state

    /** Imports gallery photos, in selection order, as new pages of this project. */
    fun importFromGallery(uris: List<Uri>) {
        viewModelScope.launch {
            val dedup = runCatching { repository.observeDedupGuardEnabled().first() }.getOrDefault(false)
            importRunner.start(projectId = projectId, uris = uris, dedupEnabled = dedup)
        }
    }

    /** Clears the import result banner. */
    fun dismissGalleryImport() = importRunner.dismiss()

    val project: StateFlow<Project?> = repository.observeProject(projectId)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val pages: StateFlow<List<QuestionPage>> = repository.observePages(projectId)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _isGenerating = MutableStateFlow(false)
    val isGenerating: StateFlow<Boolean> = _isGenerating.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    /** Updates a question page's edited stem, options, and optional mode override. */
    fun updatePage(
        pageId: String,
        questionText: String,
        options: List<String>,
        overrideMode: ProcessingMode?
    ) {
        viewModelScope.launch {
            runCatching {
                repository.updatePageTextAndMode(
                    pageId = pageId,
                    questionText = questionText,
                    options = options,
                    overrideMode = overrideMode
                )
            }.onFailure { error ->
                _errorMessage.value = error.message ?: "Failed to save question changes"
            }
        }
    }

    /** Re-runs image enhancement and offline OCR for a single question page. */
    fun reprocessPage(pageId: String) {
        viewModelScope.launch {
            runCatching {
                repository.reprocessPage(pageId)
            }.onFailure { error ->
                _errorMessage.value = error.message ?: "Failed to re-run OCR"
            }
        }
    }

    /** Re-runs image enhancement and offline OCR for all retained pages in this project. */
    fun reprocessAllPages() {
        viewModelScope.launch {
            runCatching {
                repository.reprocessProjectPages(projectId)
            }.onFailure { error ->
                _errorMessage.value = error.message ?: "Failed to re-run OCR for project"
            }
        }
    }

    /** Re-queues every FAILED page that still has its photo. */
    fun retryFailedPages() {
        viewModelScope.launch {
            runCatching {
                repository.reprocessFailedPages(projectId)
            }.onFailure { error ->
                Log.e("ProjectReviewVM", "Retry failed pages error", error)
                _errorMessage.value = error.message ?: "Failed to retry pages"
            }
        }
    }

    /** Deletes a question page and its cached image files from the project. */
    fun deletePage(pageId: String) {
        viewModelScope.launch {
            runCatching {
                repository.deletePage(pageId)
            }.onFailure { error ->
                _errorMessage.value = error.message ?: "Failed to delete page"
            }
        }
    }

    /** Compiles all pages in this project into an AI-readable PDF and invokes [onSuccess]. */
    fun generatePdf(onSuccess: () -> Unit) {
        if (_isGenerating.value) return
        viewModelScope.launch {
            _isGenerating.value = true
            _errorMessage.value = null
            try {
                val result = repository.generatePdfForProject(projectId)
                result.fold(
                    onSuccess = { onSuccess() },
                    onFailure = { error ->
                        _errorMessage.value = error.message ?: "Failed to compile PDF"
                    }
                )
            } finally {
                _isGenerating.value = false
            }
        }
    }

    /** Clears the currently displayed error message. */
    fun clearError() {
        _errorMessage.value = null
    }
}
