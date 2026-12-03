package com.resyst.qscan.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.resyst.qscan.BuildConfig

/** Runs in the new version right after it replaced the old one. */
class PackageReplacedReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val store = UpdateStore(context)
        val installing = store.installingCode
        UpdateService.deleteDownloads(context)
        store.setInstalling(0, -1)
        store.setKnown(null)
        if (installing > 0 && BuildConfig.VERSION_CODE >= installing) {
            UpdateNotifications.updated(context, BuildConfig.VERSION_NAME)
        }
    }
}
