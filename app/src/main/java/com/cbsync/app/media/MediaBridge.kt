package com.cbsync.app.media

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.KeyEvent
import com.cbsync.app.ble.DebugLog
import com.cbsync.app.data.MediaAppMode
import com.cbsync.app.data.SettingsStore
import com.cbsync.app.notifications.RideNotificationListener
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class MediaState(
    val hasNotificationAccess: Boolean = false,
    val mode: MediaAppMode = MediaAppMode.AUTO,
    val preferredPackage: String? = null,
    val activePackage: String? = null,
    val activeAppLabel: String? = null,
    val title: String? = null,
    val artist: String? = null,
    val isPlaying: Boolean = false,
    val volumePercent: Int? = null,
    val isMuted: Boolean = false,
    val sessionCount: Int = 0,
)

/**
 * Wraps MediaSessionManager / MediaController for handlebar media control.
 *
 * Modes:
 * - AUTO: controls the currently playing or most recently used active session.
 * - PREFERRED: controls the user-selected package when it has an active session; when it has
 *   none, transport/play actions dispatch a media key broadcast (and launch intent if the app
 *   has no media button receiver) to that package.
 */
class MediaBridge(
    context: Context,
    private val settingsStore: SettingsStore,
    private val appSelector: MediaAppSelector,
    private val log: DebugLog,
    private val scope: CoroutineScope,
) {
    private val appContext = context.applicationContext
    private val sessionManager = appContext.getSystemService(MediaSessionManager::class.java)
    private val audioManager = appContext.getSystemService(AudioManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val listenerComponent = ComponentName(appContext, RideNotificationListener::class.java)

    private val _state = MutableStateFlow(MediaState())
    val state: StateFlow<MediaState> = _state.asStateFlow()

    private var listenerRegistered = false
    private var controllers: List<MediaController> = emptyList()
    private val registeredCallbacks = mutableMapOf<String, Pair<MediaController, MediaController.Callback>>()
    private var lastActivePackage: String? = null
    private var lastLoggedSignature: String? = null

    private val activeSessionsListener =
        MediaSessionManager.OnActiveSessionsChangedListener { list ->
            onActiveSessionsChanged(list)
        }

    init {
        // Single collector; avoid a second startup refresh that produced duplicate [MEDIA] lines.
        scope.launch {
            settingsStore.settings.collect { refresh() }
        }
    }

    fun hasNotificationAccess(): Boolean {
        val flat = runCatching {
            Settings.Secure.getString(appContext.contentResolver, "enabled_notification_listeners")
        }.getOrNull() ?: return false
        return flat.split(':').any { entry ->
            val component = ComponentName.unflattenFromString(entry) ?: return@any false
            component.packageName == appContext.packageName &&
                component.className == listenerComponent.className
        }
    }

    /** Called from UI on resume or after returning from system notification-access settings. */
    fun refresh() {
        onMain { refreshOnMain(requestSessions = true) }
    }

    private fun refreshOnMain(requestSessions: Boolean = true) {
        val access = hasNotificationAccess()
        if (access) {
            ensureListenerRegistered()
            if (requestSessions) {
                controllers = runCatching {
                    sessionManager.getActiveSessions(listenerComponent)
                }.onFailure {
                    log.add("MEDIA", "getActiveSessions failed: ${it.message}")
                }.getOrDefault(emptyList())
            }
        } else {
            unregisterListener()
            clearCallbacks()
            controllers = emptyList()
        }
        syncCallbacks(controllers)
        updateSelectedState(access)
    }

    private fun ensureListenerRegistered() {
        if (listenerRegistered) return
        runCatching {
            sessionManager.addOnActiveSessionsChangedListener(
                activeSessionsListener,
                listenerComponent,
                mainHandler,
            )
            listenerRegistered = true
        }.onFailure {
            log.add("MEDIA", "Could not observe active sessions: ${it.message}")
        }
    }

    private fun unregisterListener() {
        if (!listenerRegistered) return
        runCatching { sessionManager.removeOnActiveSessionsChangedListener(activeSessionsListener) }
        listenerRegistered = false
    }

    private fun clearCallbacks() {
        registeredCallbacks.values.forEach { (controller, callback) ->
            runCatching { controller.unregisterCallback(callback) }
        }
        registeredCallbacks.clear()
    }

    private fun syncCallbacks(list: List<MediaController>) {
        val tokens = list.map { it.sessionToken.toString() }.toSet()
        val stale = registeredCallbacks.keys.filter { it !in tokens }
        stale.forEach { key ->
            registeredCallbacks.remove(key)?.let { (controller, callback) ->
                runCatching { controller.unregisterCallback(callback) }
            }
        }
        list.forEach { controller ->
            val key = controller.sessionToken.toString()
            if (key !in registeredCallbacks) {
                val callback = object : MediaController.Callback() {
                    override fun onPlaybackStateChanged(state: PlaybackState?) {
                        if (state?.state == PlaybackState.STATE_PLAYING) {
                            lastActivePackage = controller.packageName
                        }
                        refreshOnMain(requestSessions = false)
                    }

                    override fun onMetadataChanged(metadata: MediaMetadata?) {
                        refreshOnMain(requestSessions = false)
                    }

                    override fun onSessionDestroyed() {
                        refreshOnMain(requestSessions = true)
                    }
                }
                controller.registerCallback(callback, mainHandler)
                registeredCallbacks[key] = controller to callback
            }
        }
    }

    private fun onActiveSessionsChanged(list: List<MediaController>?) {
        controllers = list.orEmpty()
        val playing = controllers.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
        if (playing != null) {
            lastActivePackage = playing.packageName
        } else if (lastActivePackage == null) {
            lastActivePackage = controllers.firstOrNull()?.packageName
        }
        syncCallbacks(controllers)
        updateSelectedState(hasNotificationAccess())
    }

    private fun selectedController(
        settings: com.cbsync.app.data.AppSettings,
        list: List<MediaController> = controllers,
    ): MediaController? {
        if (settings.mediaAppMode == MediaAppMode.PREFERRED) {
            val preferred = settings.preferredPackage ?: return null
            return list.firstOrNull { it.packageName == preferred }
        }
        val playing = list.filter { it.playbackState?.state == PlaybackState.STATE_PLAYING }
        return playing.firstOrNull { it.packageName == lastActivePackage }
            ?: playing.firstOrNull()
            ?: list.firstOrNull { it.packageName == lastActivePackage }
            ?: list.firstOrNull()
    }

    private fun fallbackTarget(settings: com.cbsync.app.data.AppSettings): String? =
        when (settings.mediaAppMode) {
            MediaAppMode.PREFERRED -> settings.preferredPackage ?: lastActivePackage
            MediaAppMode.AUTO -> lastActivePackage ?: settings.preferredPackage
        }

    private fun updateSelectedState(access: Boolean) {
        val settings = settingsStore.settings.value
        val selected = selectedController(settings)
        val playingAny = controllers.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
        if (playingAny != null) lastActivePackage = playingAny.packageName

        val packageName = selected?.packageName
        val metadata = selected?.metadata
        val title = metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?: metadata?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
        val artist = metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
        val isPlaying = selected?.playbackState?.state == PlaybackState.STATE_PLAYING
        val maxVolume = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val volume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        val muted = runCatching { audioManager.isStreamMute(AudioManager.STREAM_MUSIC) }.getOrDefault(false)

        _state.update {
            MediaState(
                hasNotificationAccess = access,
                mode = settings.mediaAppMode,
                preferredPackage = settings.preferredPackage,
                activePackage = packageName,
                activeAppLabel = packageName?.let { pkg -> appSelector.labelFor(pkg) },
                title = title,
                artist = artist,
                isPlaying = isPlaying,
                volumePercent = if (maxVolume > 0) volume * 100 / maxVolume else null,
                isMuted = muted,
                sessionCount = controllers.size,
            )
        }

        val signature = "$packageName|$isPlaying|${title.orEmpty()}|${controllers.size}"
        if (signature != lastLoggedSignature) {
            lastLoggedSignature = signature
            if (packageName == null) {
                val target = fallbackTarget(settings)
                if (target != null) {
                    val message = "No active session; fallback target ${appSelector.labelFor(target)} ($target)"
                    log.addOnce("media-fallback-$target", "MEDIA", message)
                } else {
                    log.addOnce("media-no-active-session", "MEDIA", "No active media session")
                }
            } else {
                val nowPlaying = if (isPlaying) "playing" else "paused"
                val track = listOfNotNull(title, artist).joinToString(" — ").ifBlank { "unknown track" }
                val message = "${appSelector.labelFor(packageName)} $nowPlaying: $track"
                log.addOnce("media-status-$signature", "MEDIA", message)
            }
        }
    }

    fun togglePlayPause() = onMain {
        val settings = settingsStore.settings.value
        val controller = selectedController(settings)
        if (controller != null) {
            if (controller.playbackState?.state == PlaybackState.STATE_PLAYING) {
                controller.transportControls.pause()
                log.add("MEDIA", "Pause (${appSelector.labelFor(controller.packageName)})")
            } else {
                controller.transportControls.play()
                log.add("MEDIA", "Play (${appSelector.labelFor(controller.packageName)})")
            }
        } else {
            val target = fallbackTarget(settings)
            if (target == null) {
                log.add("MEDIA", "Play/Pause: no active session and no preferred app selected")
            } else {
                dispatchMediaKey(target, KeyEvent.KEYCODE_MEDIA_PLAY, launchIfNoReceiver = true)
            }
        }
        refreshOnMain(requestSessions = false)
    }

    /** Starts/resumes playback without toggling it off (used by auto-resume on Bike + Headset). */
    fun play() = onMain {
        val settings = settingsStore.settings.value
        val controller = selectedController(settings)
        if (controller != null) {
            if (controller.playbackState?.state != PlaybackState.STATE_PLAYING) {
                controller.transportControls.play()
                log.add("MEDIA", "Auto-resume Play (${appSelector.labelFor(controller.packageName)})")
            }
        } else {
            val target = fallbackTarget(settings)
            if (target != null) {
                dispatchMediaKey(target, KeyEvent.KEYCODE_MEDIA_PLAY, launchIfNoReceiver = true)
            } else {
                log.add("MEDIA", "Auto-resume: no active session and no preferred app")
            }
        }
        refreshOnMain(requestSessions = false)
    }

    fun nextTrack() = onMain {
        val settings = settingsStore.settings.value
        val controller = selectedController(settings)
        if (controller != null) {
            controller.transportControls.skipToNext()
            log.add("MEDIA", "Next (${appSelector.labelFor(controller.packageName)})")
        } else {
            val target = fallbackTarget(settings)
            if (target != null) {
                dispatchMediaKey(target, KeyEvent.KEYCODE_MEDIA_NEXT, launchIfNoReceiver = false)
            } else {
                log.add("MEDIA", "Next: no active session and no preferred app")
            }
        }
        refreshOnMain(requestSessions = false)
    }

    fun previousTrack() = onMain {
        val settings = settingsStore.settings.value
        val controller = selectedController(settings)
        if (controller != null) {
            controller.transportControls.skipToPrevious()
            log.add("MEDIA", "Previous (${appSelector.labelFor(controller.packageName)})")
        } else {
            val target = fallbackTarget(settings)
            if (target != null) {
                dispatchMediaKey(target, KeyEvent.KEYCODE_MEDIA_PREVIOUS, launchIfNoReceiver = false)
            } else {
                log.add("MEDIA", "Previous: no active session and no preferred app")
            }
        }
        refreshOnMain(requestSessions = false)
    }

    fun volumeUp() = onMain {
        audioManager.adjustStreamVolume(
            AudioManager.STREAM_MUSIC,
            AudioManager.ADJUST_RAISE,
            AudioManager.FLAG_SHOW_UI,
        )
        log.add("MEDIA", "Volume up -> ${volumeLabel()}")
        refreshOnMain(requestSessions = false)
    }

    fun volumeDown() = onMain {
        audioManager.adjustStreamVolume(
            AudioManager.STREAM_MUSIC,
            AudioManager.ADJUST_LOWER,
            AudioManager.FLAG_SHOW_UI,
        )
        log.add("MEDIA", "Volume down -> ${volumeLabel()}")
        refreshOnMain(requestSessions = false)
    }

    fun toggleMute() = onMain {
        val muted = runCatching { audioManager.isStreamMute(AudioManager.STREAM_MUSIC) }.getOrDefault(false)
        audioManager.adjustStreamVolume(
            AudioManager.STREAM_MUSIC,
            if (muted) AudioManager.ADJUST_UNMUTE else AudioManager.ADJUST_MUTE,
            AudioManager.FLAG_SHOW_UI,
        )
        log.add("MEDIA", if (muted) "Unmuted -> ${volumeLabel()}" else "Muted")
        refreshOnMain(requestSessions = false)
    }

    private fun volumeLabel(): String {
        val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val current = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        return if (max > 0) "$current/$max (${current * 100 / max}%)" else current.toString()
    }

    private fun dispatchMediaKey(packageName: String, keyCode: Int, launchIfNoReceiver: Boolean) {
        val label = appSelector.labelFor(packageName)
        val hasReceiver = appSelector.hasMediaButtonReceiver(packageName)
        if (hasReceiver) {
            val intent = Intent(Intent.ACTION_MEDIA_BUTTON).apply {
                setPackage(packageName)
                putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
            }
            appContext.sendBroadcast(intent)
            log.add("MEDIA", "Sent key ${KeyEvent.keyCodeToString(keyCode)} to $label ($packageName)")
        } else if (launchIfNoReceiver) {
            val launch = appContext.packageManager.getLaunchIntentForPackage(packageName)
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { appContext.startActivity(launch) }
                    .onFailure { log.add("MEDIA", "Launch $label failed: ${it.message}") }
                log.add("MEDIA", "Launched $label ($packageName) to start playback")
            } else {
                log.add("MEDIA", "$label has no media button receiver or launch intent")
            }
        } else {
            log.add("MEDIA", "$label has no media button receiver")
        }
    }

    fun close() {
        onMain {
            unregisterListener()
            clearCallbacks()
            controllers = emptyList()
        }
    }

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else mainHandler.post(block)
    }
}
