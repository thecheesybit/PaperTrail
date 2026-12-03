package com.resyst.qscan.data.local.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "qscan_prefs")

/** DataStore-backed user preferences for application theme and scanner guardrails. */
class ThemePreferences(private val context: Context) {

    private val darkThemeKey = booleanPreferencesKey("is_dark_theme")
    private val autoCaptureKey = booleanPreferencesKey("auto_capture_enabled")
    private val blurGuardKey = booleanPreferencesKey("blur_guard_enabled")
    private val dedupGuardKey = booleanPreferencesKey("dedup_guard_enabled")

    /** Emits whether dark theme is active; defaults to `true`. */
    val isDarkTheme: Flow<Boolean> = observeBoolean(darkThemeKey)

    /** Emits whether automatic shutter capture on lock is enabled; defaults to `true`. */
    val autoCaptureEnabled: Flow<Boolean> = observeBoolean(autoCaptureKey)

    /** Emits whether post-capture blur warnings/guards are enabled; defaults to `true`. */
    val blurGuardEnabled: Flow<Boolean> = observeBoolean(blurGuardKey)

    /** Emits whether near-duplicate capture detection is enabled; defaults to `true`. */
    val dedupGuardEnabled: Flow<Boolean> = observeBoolean(dedupGuardKey)

    /** Persists the user's dark theme preference. */
    suspend fun setDarkTheme(isDark: Boolean) = setBoolean(darkThemeKey, isDark)

    /** Persists whether auto-capture is enabled. */
    suspend fun setAutoCaptureEnabled(enabled: Boolean) = setBoolean(autoCaptureKey, enabled)

    /** Persists whether blur guard is enabled. */
    suspend fun setBlurGuardEnabled(enabled: Boolean) = setBoolean(blurGuardKey, enabled)

    /** Persists whether near-duplicate guard is enabled. */
    suspend fun setDedupGuardEnabled(enabled: Boolean) = setBoolean(dedupGuardKey, enabled)

    private fun observeBoolean(key: Preferences.Key<Boolean>, default: Boolean = true): Flow<Boolean> =
        context.dataStore.data.map { prefs -> prefs[key] ?: default }

    private suspend fun setBoolean(key: Preferences.Key<Boolean>, value: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[key] = value
        }
    }
}
