package com.resyst.qscan.update

import android.Manifest
import android.app.Activity
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/** Shows the "Update available" dialog (and its progress/error states) and asks for notification permission once. */
@Composable
fun UpdateDialogHost() {
    val context = LocalContext.current
    val state by Updater.state.collectAsStateWithLifecycle()

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33 && Updater.shouldAskNotificationPermission(context)) {
            Updater.markNotificationPermissionAsked()
            permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    val manifest = state.manifest
    if (!state.dialogVisible || manifest == null) return

    val activity = context as? Activity
    AlertDialog(
        onDismissRequest = Updater::snooze,
        title = { Text("Update available — v${manifest.versionName}") },
        text = { DialogBody(state, manifest) },
        confirmButton = {
            when (state.phase) {
                UpdatePhase.AVAILABLE -> TextButton(onClick = Updater::startUpdate) { Text("Update") }
                UpdatePhase.FAILED -> TextButton(onClick = Updater::startUpdate) { Text("Retry") }
                UpdatePhase.NEEDS_PERMISSION -> TextButton(
                    onClick = { activity?.let(Updater::openInstallPermissionSettings) }
                ) { Text("Open settings") }
                else -> Unit
            }
        },
        dismissButton = {
            TextButton(onClick = Updater::snooze) {
                Text(if (state.busy) "Hide" else "Later")
            }
        }
    )
}

@Composable
private fun DialogBody(state: UpdateUiState, manifest: UpdateManifest) {
    Column(Modifier.fillMaxWidth()) {
        when (state.phase) {
            UpdatePhase.NEEDS_PERMISSION -> Text(
                "To install updates, allow PaperTrail under \"Install unknown apps\", then come back. " +
                    "The update continues automatically."
            )
            UpdatePhase.FAILED -> Text(state.message ?: "The update failed.", color = MaterialTheme.colorScheme.error)
            UpdatePhase.DOWNLOADING, UpdatePhase.VERIFYING, UpdatePhase.INSTALLING -> Progress(state)
            else -> Notes(manifest)
        }
    }
}

@Composable
private fun Notes(manifest: UpdateManifest) {
    Column(Modifier.heightIn(max = 240.dp).verticalScroll(rememberScrollState())) {
        Text(manifest.notes.ifBlank { "A new version of PaperTrail is ready. Your projects and settings are kept." })
    }
}

@Composable
private fun Progress(state: UpdateUiState) {
    val label = when (state.phase) {
        UpdatePhase.VERIFYING -> "Verifying…"
        UpdatePhase.INSTALLING -> "Installing…"
        else -> if (state.percent >= 0) "Downloading ${state.percent}%" else "Downloading…"
    }
    Text(label)
    Spacer(Modifier.height(8.dp))
    if (state.phase == UpdatePhase.DOWNLOADING && state.percent >= 0) {
        LinearProgressIndicator(progress = { state.percent / 100f }, modifier = Modifier.fillMaxWidth())
    } else {
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
    }
}
