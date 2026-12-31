package com.cbsync.app.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

enum class MediaAppMode(val label: String) {
    AUTO("Auto (Active Player)"),
    PREFERRED("Preferred App"),
}

data class AppSettings(
    val mediaAppMode: MediaAppMode = MediaAppMode.AUTO,
    val preferredPackage: String? = null,
    val showAllApps: Boolean = false,
    val spokenNavigationEnabled: Boolean = false,
)

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "cbsync_settings")

/**
 * Non-sensitive app preferences. Secrets stay in [SecureStore].
 */
class SettingsStore(context: Context, scope: CoroutineScope) {
    private val appContext = context.applicationContext
    private val prefs = appContext.settingsDataStore

    val settings: StateFlow<AppSettings> = prefs.data
        .map { p ->
            val mode = when (p[KEY_MEDIA_MODE]) {
                MediaAppMode.PREFERRED.name -> MediaAppMode.PREFERRED
                else -> MediaAppMode.AUTO
            }
            AppSettings(
                mediaAppMode = mode,
                preferredPackage = p[KEY_PREFERRED_PACKAGE]?.takeIf { it.isNotBlank() },
                showAllApps = p[KEY_SHOW_ALL_APPS] ?: false,
                spokenNavigationEnabled = p[KEY_SPOKEN_NAV] ?: false,
            )
        }
        .stateIn(scope, SharingStarted.Eagerly, AppSettings())

    suspend fun setMediaAppMode(mode: MediaAppMode) {
        prefs.edit { it[KEY_MEDIA_MODE] = mode.name }
    }

    suspend fun setPreferredPackage(packageName: String?) {
        prefs.edit {
            if (packageName.isNullOrBlank()) it.remove(KEY_PREFERRED_PACKAGE)
            else it[KEY_PREFERRED_PACKAGE] = packageName
        }
    }

    suspend fun setShowAllApps(show: Boolean) {
        prefs.edit { it[KEY_SHOW_ALL_APPS] = show }
    }

    suspend fun setSpokenNavigationEnabled(enabled: Boolean) {
        prefs.edit { it[KEY_SPOKEN_NAV] = enabled }
    }

    private companion object {
        val KEY_MEDIA_MODE = stringPreferencesKey("media_app_mode")
        val KEY_PREFERRED_PACKAGE = stringPreferencesKey("preferred_media_package")
        val KEY_SHOW_ALL_APPS = booleanPreferencesKey("media_show_all_apps")
        val KEY_SPOKEN_NAV = booleanPreferencesKey("spoken_navigation")
    }
}
