package com.resyst.qscan.update

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.updateDataStore: DataStore<Preferences> by preferencesDataStore(name = "qscan_update_prefs")

/** User-facing updater setting (DataStore, like the other preferences). */
internal class UpdatePreferences(private val context: Context) {
    private val autoCheckKey = booleanPreferencesKey("auto_update_check")

    /** Emits whether automatic update checks are on; defaults to `true`. */
    val autoCheckEnabled: Flow<Boolean> = context.updateDataStore.data.map { it[autoCheckKey] ?: true }

    suspend fun setAutoCheckEnabled(enabled: Boolean) {
        context.updateDataStore.edit { it[autoCheckKey] = enabled }
    }
}
