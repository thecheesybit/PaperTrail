package com.resyst.qscan.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.util.Log

/** Status of our install session. Not exported: only the system holds the PendingIntent. */
class InstallReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val store = UpdateStore(context)
        val session = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
        if (session != store.sessionId) return // an abandoned, older session
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        Log.i(UpdateConfig.TAG, "install status $status ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")

        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> handleConfirm(context, intent)
            PackageInstaller.STATUS_SUCCESS -> Unit // PackageReplacedReceiver runs in the new version
            else -> fail(context, store, messageFor(status))
        }
    }

    @Suppress("DEPRECATION")
    private fun handleConfirm(context: Context, intent: Intent) {
        val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
        if (confirm == null) {
            fail(context, UpdateStore(context), messageFor(PackageInstaller.STATUS_FAILURE))
            return
        }
        confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Updater.inForeground) {
            context.startActivity(confirm)
        } else {
            UpdateNotifications.confirmNeeded(context, confirm)
        }
    }

    private fun fail(context: Context, store: UpdateStore, message: String) {
        store.setInstalling(0, -1)
        Updater.reportFailure(context, message)
    }

    private fun messageFor(status: Int): String = when (status) {
        PackageInstaller.STATUS_FAILURE_ABORTED -> "The installation was cancelled. Tap Retry to try again."
        PackageInstaller.STATUS_FAILURE_STORAGE -> "Not enough storage to install the update. Free some space and retry."
        PackageInstaller.STATUS_FAILURE_BLOCKED -> "Android blocked the installation. Check Play Protect or device policy."
        PackageInstaller.STATUS_FAILURE_CONFLICT,
        PackageInstaller.STATUS_FAILURE_INCOMPATIBLE ->
            "This update does not match the installed app. Your data is safe; please reinstall from the official release."
        else -> "The update could not be installed. Tap Retry to try again."
    }
}
