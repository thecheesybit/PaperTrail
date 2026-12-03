package com.resyst.qscan.ui.screens.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.resyst.qscan.domain.model.Project
import com.resyst.qscan.domain.repository.QScanRepository
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * ViewModel for the Scan tab, exposing active session drafts and creating new scan sessions.
 */
class HomeViewModel(
    private val repository: QScanRepository
) : ViewModel() {

    val projects: StateFlow<List<Project>> = repository.observeProjects()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = emptyList()
        )

    val recentDraft: StateFlow<Project?> = repository.observeProjects()
        .map { list ->
            list.firstOrNull { it.photosRetained || it.pageCount > 0 }
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = null
        )

    /** Creates a new scan session with [name] and invokes [onCreated] with its generated ID. */
    fun createProject(name: String, onCreated: (String) -> Unit) {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) return
        viewModelScope.launch {
            val created = repository.createProject(cleanName)
            onCreated(created.id)
        }
    }
}
