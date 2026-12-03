package com.resyst.qscan.update

import android.content.Context
import androidx.core.content.edit

/** Small synchronous state the receivers and service need (SharedPreferences; DataStore is async). */
internal class UpdateStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("update_state", Context.MODE_PRIVATE)

    fun known(): UpdateManifest? = UpdateManifest.parse(prefs.getString(KEY_KNOWN, null))
    fun setKnown(m: UpdateManifest?) = prefs.edit { if (m == null) remove(KEY_KNOWN) else putString(KEY_KNOWN, m.toJson()) }

    var lastCheckMs: Long
        get() = prefs.getLong(KEY_LAST_CHECK, 0L)
        set(v) = prefs.edit { putLong(KEY_LAST_CHECK, v) }

    var notifiedCode: Int
        get() = prefs.getInt(KEY_NOTIFIED, 0)
        set(v) = prefs.edit { putInt(KEY_NOTIFIED, v) }

    var askedNotifications: Boolean
        get() = prefs.getBoolean(KEY_ASKED_NOTIF, false)
        set(v) = prefs.edit { putBoolean(KEY_ASKED_NOTIF, v) }

    val installingCode: Int get() = prefs.getInt(KEY_INSTALLING_CODE, 0)
    val sessionId: Int get() = prefs.getInt(KEY_SESSION, -1)

    fun setInstalling(code: Int, sessionId: Int) = prefs.edit {
        putInt(KEY_INSTALLING_CODE, code)
        putInt(KEY_SESSION, sessionId)
    }

    private companion object {
        const val KEY_KNOWN = "known"
        const val KEY_LAST_CHECK = "last_check"
        const val KEY_NOTIFIED = "notified_code"
        const val KEY_ASKED_NOTIF = "asked_notifications"
        const val KEY_INSTALLING_CODE = "installing_code"
        const val KEY_SESSION = "session_id"
    }
}
