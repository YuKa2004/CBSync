package com.cbsync.app.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
    val spokenAlertsEnabled: Boolean = true,
    val speakAlertsOnlyWithHeadset: Boolean = true,
    val autoResumeMusicOnConnect: Boolean = false,
    val autoConnectEnabled: Boolean = true,
    val autoSleepTimeoutSec: Int = 60,
)

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "cbsync_settings")

/**
 * Non-sensitive app preferences. Secrets stay in [SecureStore].
 */
class SettingsStore(context: Context, scope: CoroutineScope) {
    private val appContext = context.applicationContext
    private val prefs = appContext.settingsDataStore

    private val _loaded = MutableStateFlow(false)
    /** Flips true after the first persisted preferences snapshot has been read. */
    val loaded: StateFlow<Boolean> = _loaded.asStateFlow()

    val settings: StateFlow<AppSettings> = prefs.data
        .map { p ->
            _loaded.value = true
            val mode = when (p[KEY_MEDIA_MODE]) {
                MediaAppMode.PREFERRED.name -> MediaAppMode.PREFERRED
                else -> MediaAppMode.AUTO
            }
            AppSettings(
                mediaAppMode = mode,
                preferredPackage = p[KEY_PREFERRED_PACKAGE]?.takeIf { it.isNotBlank() },
                showAllApps = p[KEY_SHOW_ALL_APPS] ?: false,
                spokenNavigationEnabled = p[KEY_SPOKEN_NAV] ?: false,
                spokenAlertsEnabled = p[KEY_SPOKEN_ALERTS] ?: true,
                speakAlertsOnlyWithHeadset = p[KEY_ALERTS_HEADSET_ONLY] ?: true,
                autoResumeMusicOnConnect = p[KEY_AUTO_RESUME_MUSIC] ?: false,
                autoConnectEnabled = p[KEY_AUTO_CONNECT] ?: true,
                autoSleepTimeoutSec = (p[KEY_AUTO_SLEEP_SEC] ?: DEFAULT_AUTO_SLEEP_SEC)
                    .coerceIn(MIN_AUTO_SLEEP_SEC, MAX_AUTO_SLEEP_SEC),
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

    suspend fun setSpokenAlertsEnabled(enabled: Boolean) {
        prefs.edit { it[KEY_SPOKEN_ALERTS] = enabled }
    }

    suspend fun setSpeakAlertsOnlyWithHeadset(enabled: Boolean) {
        prefs.edit { it[KEY_ALERTS_HEADSET_ONLY] = enabled }
    }

    suspend fun setAutoResumeMusicOnConnect(enabled: Boolean) {
        prefs.edit { it[KEY_AUTO_RESUME_MUSIC] = enabled }
    }

    suspend fun setAutoConnectEnabled(enabled: Boolean) {
        prefs.edit { it[KEY_AUTO_CONNECT] = enabled }
    }

    suspend fun setAutoSleepTimeoutSec(seconds: Int) {
        prefs.edit {
            it[KEY_AUTO_SLEEP_SEC] = seconds.coerceIn(MIN_AUTO_SLEEP_SEC, MAX_AUTO_SLEEP_SEC)
        }
    }

    private companion object {
        const val DEFAULT_AUTO_SLEEP_SEC = 60
        const val MIN_AUTO_SLEEP_SEC = 15
        const val MAX_AUTO_SLEEP_SEC = 3600

        val KEY_MEDIA_MODE = stringPreferencesKey("media_app_mode")
        val KEY_PREFERRED_PACKAGE = stringPreferencesKey("preferred_media_package")
        val KEY_SHOW_ALL_APPS = booleanPreferencesKey("media_show_all_apps")
        val KEY_SPOKEN_NAV = booleanPreferencesKey("spoken_navigation")
        val KEY_SPOKEN_ALERTS = booleanPreferencesKey("spoken_alerts")
        val KEY_ALERTS_HEADSET_ONLY = booleanPreferencesKey("alerts_headset_only")
        val KEY_AUTO_RESUME_MUSIC = booleanPreferencesKey("auto_resume_music")
        val KEY_AUTO_CONNECT = booleanPreferencesKey("auto_connect_enabled")
        val KEY_AUTO_SLEEP_SEC = intPreferencesKey("auto_sleep_timeout_sec")
    }
}
