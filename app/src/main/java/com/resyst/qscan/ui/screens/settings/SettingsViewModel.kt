package com.resyst.qscan.ui.screens.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.resyst.qscan.domain.repository.QScanRepository
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * ViewModel for the Settings tab managing appearance, smart scanner guardrails, and persistence.
 */
class SettingsViewModel(
    private val repository: QScanRepository
) : ViewModel() {

    val isDarkTheme: StateFlow<Boolean> = repository.observeIsDarkTheme()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = true
        )

    val autoCaptureEnabled: StateFlow<Boolean> = repository.observeAutoCaptureEnabled()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = true
        )

    val blurGuardEnabled: StateFlow<Boolean> = repository.observeBlurGuardEnabled()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = true
        )

    val dedupGuardEnabled: StateFlow<Boolean> = repository.observeDedupGuardEnabled()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = true
        )

    /** Persists the user's dark theme preference. */
    fun setDarkTheme(isDark: Boolean) {
        viewModelScope.launch {
            repository.setDarkTheme(isDark)
        }
    }

    /** Persists whether hands-free auto-capture on alignment lock is enabled. */
    fun setAutoCaptureEnabled(enabled: Boolean) {
        viewModelScope.launch {
            repository.setAutoCaptureEnabled(enabled)
        }
    }

    /** Persists whether post-capture blur rejection guard is enabled. */
    fun setBlurGuardEnabled(enabled: Boolean) {
        viewModelScope.launch {
            repository.setBlurGuardEnabled(enabled)
        }
    }

    /** Persists whether duplicate question guard is enabled. */
    fun setDedupGuardEnabled(enabled: Boolean) {
        viewModelScope.launch {
            repository.setDedupGuardEnabled(enabled)
        }
    }
}
