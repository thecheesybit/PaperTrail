package com.resyst.qscan.update

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class UpdatePhase {
    IDLE, CHECKING, UP_TO_DATE, CHECK_FAILED, AVAILABLE, NEEDS_PERMISSION,
    DOWNLOADING, VERIFYING, INSTALLING, FAILED
}

/** Everything the UI shows about the updater. Immutable; replaced on every change. */
data class UpdateUiState(
    val phase: UpdatePhase = UpdatePhase.IDLE,
    val manifest: UpdateManifest? = null,
    /** 0..100, or -1 when unknown. */
    val percent: Int = -1,
    val message: String? = null,
    /** versionCode the user postponed with "Later" (until the next launch). */
    val snoozedCode: Int = 0
) {
    val busy: Boolean
        get() = phase == UpdatePhase.DOWNLOADING || phase == UpdatePhase.VERIFYING || phase == UpdatePhase.INSTALLING

    /** Whether the update dialog should be on screen. */
    val dialogVisible: Boolean
        get() = manifest != null && manifest.versionCode != snoozedCode && phase in DIALOG_PHASES

    private companion object {
        val DIALOG_PHASES = setOf(
            UpdatePhase.AVAILABLE, UpdatePhase.NEEDS_PERMISSION, UpdatePhase.DOWNLOADING,
            UpdatePhase.VERIFYING, UpdatePhase.INSTALLING, UpdatePhase.FAILED
        )
    }
}

/** Process-wide updater state shared by the UI, the download service and the install receiver. */
internal object UpdateState {
    private val _state = MutableStateFlow(UpdateUiState())
    val state: StateFlow<UpdateUiState> = _state.asStateFlow()
    val current: UpdateUiState get() = _state.value

    fun modify(transform: (UpdateUiState) -> UpdateUiState) = _state.update(transform)

    fun phase(phase: UpdatePhase, percent: Int = -1, message: String? = null) =
        modify { it.copy(phase = phase, percent = percent, message = message) }
}
