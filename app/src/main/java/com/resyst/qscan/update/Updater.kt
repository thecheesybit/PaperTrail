package com.resyst.qscan.update

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat
import com.resyst.qscan.BuildConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/** Entry point of the self-updater: version checks, the update flow and its state. Call [init] once. */
object Updater {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var appContext: Context
    private lateinit var store: UpdateStore
    private lateinit var prefs: UpdatePreferences

    /** True while MainActivity is resumed. */
    @Volatile
    var inForeground: Boolean = false
        private set

    val state: StateFlow<UpdateUiState> get() = UpdateState.state
    val autoCheckEnabled: Flow<Boolean> get() = prefs.autoCheckEnabled

    fun init(context: Context) {
        appContext = context.applicationContext
        store = UpdateStore(appContext)
        prefs = UpdatePreferences(appContext)
        UpdateNotifications.createChannels(appContext)
        restoreKnown()
        scope.launch {
            prefs.autoCheckEnabled.distinctUntilChanged().collect { UpdateScheduler.apply(appContext, it) }
        }
    }

    suspend fun setAutoCheck(enabled: Boolean) = prefs.setAutoCheckEnabled(enabled)

    /** A previously found release still newer than this build is offered again on launch. */
    private fun restoreKnown() {
        val known = store.known()
        if (known != null && UpdatePolicy.isNewer(BuildConfig.VERSION_CODE, known.versionCode)) {
            UpdateState.modify { it.copy(phase = UpdatePhase.AVAILABLE, manifest = known) }
        } else {
            store.setKnown(null)
        }
    }

    // ---- lifecycle hooks (MainActivity) ----

    fun onResume() {
        inForeground = true
        val s = UpdateState.current
        if (s.phase == UpdatePhase.NEEDS_PERMISSION && canInstall()) {
            startUpdate()
        } else {
            scope.launch { check(force = false) }
        }
    }

    fun onPause() {
        inForeground = false
    }

    // ---- checking ----

    /**
     * Reads version.json (subject to throttling unless [force]) and updates the state.
     * [background] checks post a notification when a new release is found and the app is not open.
     */
    suspend fun check(force: Boolean, background: Boolean = false): CheckOutcome {
        if (!::appContext.isInitialized) return CheckOutcome.SKIPPED
        // Debug builds use a ".debug" applicationId; release APKs can never install over them.
        if (appContext.packageName != UpdateConfig.PACKAGE_NAME) return CheckOutcome.SKIPPED
        val auto = prefs.autoCheckEnabled.first()
        val now = System.currentTimeMillis()
        if (!UpdatePolicy.shouldCheck(now, store.lastCheckMs, UpdateConfig.CHECK_INTERVAL_MS, force, auto)) {
            return CheckOutcome.SKIPPED
        }
        if (UpdateState.current.busy) return CheckOutcome.SKIPPED
        if (force) UpdateState.phase(UpdatePhase.CHECKING)

        val fetched = try {
            withContext(Dispatchers.IO) { UpdateChecker.fetch() }
        } catch (e: IOException) {
            Log.i(UpdateConfig.TAG, "version check failed: ${e.message}")
            if (force) UpdateState.phase(UpdatePhase.CHECK_FAILED)
            return CheckOutcome.FAILED
        }
        store.lastCheckMs = now
        return if (UpdatePolicy.isNewer(BuildConfig.VERSION_CODE, fetched.versionCode)) {
            onNewer(fetched, force, background)
            CheckOutcome.AVAILABLE
        } else {
            onUpToDate(force)
            CheckOutcome.UP_TO_DATE
        }
    }

    private fun onNewer(m: UpdateManifest, force: Boolean, background: Boolean) {
        store.setKnown(m)
        if (!UpdateState.current.busy) {
            UpdateState.modify {
                it.copy(
                    phase = UpdatePhase.AVAILABLE, manifest = m, percent = -1, message = null,
                    snoozedCode = if (force) 0 else it.snoozedCode
                )
            }
        }
        if (background && !inForeground &&
            UpdatePolicy.shouldNotify(BuildConfig.VERSION_CODE, m.versionCode, store.notifiedCode)
        ) {
            store.notifiedCode = m.versionCode
            UpdateNotifications.available(appContext, m)
        }
    }

    private fun onUpToDate(force: Boolean) {
        store.setKnown(null)
        val s = UpdateState.current
        when {
            s.busy -> Unit
            force -> UpdateState.modify { UpdateUiState(phase = UpdatePhase.UP_TO_DATE, snoozedCode = it.snoozedCode) }
            s.phase == UpdatePhase.AVAILABLE || s.phase == UpdatePhase.UP_TO_DATE -> UpdateState.modify { UpdateUiState() }
        }
    }

    // ---- the update itself ----

    /** "Later": hides the dialog for this release until the next launch. */
    fun snooze() {
        val code = UpdateState.current.manifest?.versionCode ?: return
        UpdateState.modify { it.copy(snoozedCode = code) }
    }

    /** "Update": download, verify, install. Sends the user to the unknown-sources switch first when needed. */
    fun startUpdate() {
        val known = store.known() ?: return
        UpdateState.modify { it.copy(manifest = known, snoozedCode = 0) }
        if (!canInstall()) {
            UpdateState.phase(UpdatePhase.NEEDS_PERMISSION)
            return
        }
        UpdateState.phase(UpdatePhase.DOWNLOADING)
        UpdateService.start(appContext)
    }

    fun openInstallPermissionSettings(activity: Activity) {
        val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}"))
        try {
            activity.startActivity(intent)
        } catch (e: RuntimeException) {
            Log.w(UpdateConfig.TAG, "cannot open install settings: ${e.message}")
        }
    }

    internal fun reportFailure(context: Context, message: String) {
        UpdateState.modify { it.copy(phase = UpdatePhase.FAILED, percent = -1, message = message, snoozedCode = 0) }
        if (!inForeground) UpdateNotifications.failed(context, message)
    }

    private fun canInstall(): Boolean = appContext.packageManager.canRequestPackageInstalls()

    // ---- notification permission (asked once) ----

    fun shouldAskNotificationPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 33 || !::store.isInitialized || store.askedNotifications) return false
        return ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
    }

    fun markNotificationPermissionAsked() {
        store.askedNotifications = true
    }

    enum class CheckOutcome { SKIPPED, FAILED, UP_TO_DATE, AVAILABLE }
}
