package com.cbsync.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Binder
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.cbsync.app.MainActivity
import com.cbsync.app.R
import com.cbsync.app.assistant.AssistantTrigger
import com.cbsync.app.ble.BleManager
import com.cbsync.app.ble.BleState
import com.cbsync.app.ble.DebugLog
import com.cbsync.app.ble.FrameCodec
import com.cbsync.app.ble.VehicleInfoRepository
import com.cbsync.app.companion.BikeCompanionManager
import com.cbsync.app.data.SecureStore
import com.cbsync.app.data.SettingsStore
import com.cbsync.app.input.ButtonRouter
import com.cbsync.app.input.GestureAction
import com.cbsync.app.input.GestureMapping
import com.cbsync.app.media.HeadsetMonitor
import com.cbsync.app.media.MediaAppSelector
import com.cbsync.app.media.MediaBridge
import com.cbsync.app.media.TtsEngine
import com.cbsync.app.notifications.BlocklistStore
import com.cbsync.app.notifications.NavEvent
import com.cbsync.app.notifications.NotificationAlert
import com.cbsync.app.notifications.NotificationAnnouncementQueue
import com.cbsync.app.notifications.NotificationBus
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Foreground service that owns the BLE connection and input routing so scanning and logging
 * continue while the UI is backgrounded.
 */
class RideService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    lateinit var log: DebugLog
        private set
    lateinit var secureStore: SecureStore
        private set
    lateinit var vehicleInfoRepository: VehicleInfoRepository
        private set
    lateinit var bleManager: BleManager
        private set
    lateinit var buttonRouter: ButtonRouter
        private set
    lateinit var settingsStore: SettingsStore
        private set
    lateinit var mediaAppSelector: MediaAppSelector
        private set
    lateinit var mediaBridge: MediaBridge
        private set
    lateinit var ttsEngine: TtsEngine
        private set
    lateinit var blocklistStore: BlocklistStore
        private set
    lateinit var assistantTrigger: AssistantTrigger
        private set
    lateinit var headsetMonitor: HeadsetMonitor
        private set
    lateinit var companionManager: BikeCompanionManager
        private set
    private lateinit var announcementQueue: NotificationAnnouncementQueue

    val phoneMode: StateFlow<com.cbsync.app.ble.PhoneMode>
        get() = bleManager.phoneMode

    private val _activeNav = MutableStateFlow<NavEvent?>(null)
    val activeNav: StateFlow<NavEvent?> = _activeNav.asStateFlow()

    private val binder = LocalBinder()
    @Volatile
    private var foregroundStarted = false

    private var sleepTimeoutJob: Job? = null
    private var navClearJob: Job? = null
    private var disconnectedSinceElapsed: Long? = null
    private var initialAutoConnectDone = false
    private var autoResumeArmed = true

    inner class LocalBinder : Binder() {
        val service: RideService
            get() = this@RideService
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        log = DebugLog.shared
        secureStore = SecureStore(applicationContext)
        vehicleInfoRepository = VehicleInfoRepository(log)
        bleManager = BleManager(
            context = applicationContext,
            secureStore = secureStore,
            log = log,
            scope = serviceScope,
            vehicleInfoRepository = vehicleInfoRepository,
        )
        buttonRouter = ButtonRouter(serviceScope)
        settingsStore = SettingsStore(applicationContext, serviceScope)
        blocklistStore = BlocklistStore.get(applicationContext)
        mediaAppSelector = MediaAppSelector(applicationContext)
        ttsEngine = TtsEngine(applicationContext, log, serviceScope)
        headsetMonitor = HeadsetMonitor(applicationContext, log)
        companionManager = BikeCompanionManager(applicationContext, log)
        assistantTrigger = AssistantTrigger(
            context = applicationContext,
            log = log,
            scope = serviceScope,
            stopSpeech = { ttsEngine.stop() },
        )
        announcementQueue = NotificationAnnouncementQueue(
            scope = serviceScope,
            speak = { text -> ttsEngine.speak(text) },
            log = log,
        )
        mediaBridge = MediaBridge(
            context = applicationContext,
            settingsStore = settingsStore,
            appSelector = mediaAppSelector,
            log = log,
            scope = serviceScope,
        )
        // Observe bike presence only while Auto-Connect is enabled. The first persisted
        // settings snapshot must be loaded before deciding whether to register observation.
        serviceScope.launch {
            settingsStore.loaded.first { it }
            settingsStore.settings
                .map { it.autoConnectEnabled }
                .distinctUntilChanged()
                .collect { enabled ->
                    if (enabled) companionManager.observeAllAssociations()
                    else companionManager.stopObservingAll()
                }
        }

        serviceScope.launch {
            bleManager.rawButtons.collect { event ->
                buttonRouter.onRawOpcode(event.raw)
            }
        }
        serviceScope.launch {
            buttonRouter.events.collect { event ->
                log.add(
                    "BUTTON",
                    "${event.button.displayName} ${event.gesture.label} (raw=0x%02X)".format(event.rawOpcode),
                )
                val action = GestureMapping.actionFor(event.button, event.gesture)
                when (action) {
                    GestureAction.PLAY_PAUSE -> mediaBridge.togglePlayPause()
                    GestureAction.NEXT_TRACK -> mediaBridge.nextTrack()
                    GestureAction.PREVIOUS_TRACK -> mediaBridge.previousTrack()
                    GestureAction.VOLUME_UP -> mediaBridge.volumeUp()
                    GestureAction.VOLUME_DOWN -> mediaBridge.volumeDown()
                    GestureAction.VOLUME_MUTE -> mediaBridge.toggleMute()
                    GestureAction.SPEAK_TEST ->
                        ttsEngine.speak("This is a CBSync test announcement. Media controls are ready.")
                    GestureAction.STOP_ANNOUNCEMENT -> ttsEngine.stop()
                    GestureAction.STOP_TTS_OR_MUTE -> {
                        if (ttsEngine.status.value.speaking) ttsEngine.stop() else mediaBridge.toggleMute()
                    }
                    GestureAction.TRIGGER_ASSISTANT -> assistantTrigger.trigger()
                    GestureAction.NONE -> Unit
                }
                if (action != GestureAction.NONE) {
                    log.add("INPUT", action.description)
                }
            }
        }
        serviceScope.launch {
            bleManager.state.collect { state ->
                handleBleState(state)
            }
        }
        serviceScope.launch {
            NotificationBus.alerts.collect { alert ->
                handleNotificationAlert(alert)
            }
        }
        serviceScope.launch {
            NotificationBus.navEvents.collect { event ->
                handleNavEvent(event)
            }
        }
        serviceScope.launch {
            combine(
                bleManager.state,
                headsetMonitor.state,
                settingsStore.settings,
            ) { ble, headset, settings -> Triple(ble, headset, settings) }
                .collect { (ble, headset, settings) ->
                    val bikeReady = ble is BleState.Ready
                    val bothConnected = bikeReady && headset.connected
                    if (!bothConnected) {
                        autoResumeArmed = true
                    } else if (autoResumeArmed) {
                        autoResumeArmed = false
                        if (settings.autoResumeMusicOnConnect) {
                            log.add("AUTO", "Bike + headset connected; auto-resuming music")
                            mediaBridge.play()
                        }
                    }
                }
        }
    }

    private fun handleBleState(state: BleState) {
        updateNotification(state)
        when (state) {
            BleState.Ready -> {
                cancelSleepTimer()
                disconnectedSinceElapsed = null
            }
            is BleState.Reconnecting,
            BleState.Disconnected,
            is BleState.Error,
            -> {
                // The disconnected episode starts at the first link-down state and is not
                // reset by intermediate reconnect attempts. Only Ready clears it.
                armSleepTimer()
            }
            BleState.Connecting,
            BleState.Discovering,
            BleState.Authenticating,
            BleState.Subscribing,
            -> {
                // Keep any timer already armed by the preceding disconnect episode; a fresh
                // connect with no prior link-down does not start the auto-sleep countdown.
            }
            BleState.Scanning,
            BleState.Idle,
            -> {
                cancelSleepTimer()
                disconnectedSinceElapsed = null
            }
        }
    }

    private fun cancelSleepTimer() {
        sleepTimeoutJob?.cancel()
        sleepTimeoutJob = null
    }

    private fun armSleepTimer() {
        if (sleepTimeoutJob?.isActive == true) return
        val startedAt = disconnectedSinceElapsed
            ?: SystemClock.elapsedRealtime().also { disconnectedSinceElapsed = it }
        val timeoutSec = settingsStore.settings.value.autoSleepTimeoutSec.coerceAtLeast(15)
        val elapsedMs = SystemClock.elapsedRealtime() - startedAt
        val remainingMs = (timeoutSec * 1000L - elapsedMs).coerceAtLeast(0L)
        if (remainingMs <= 0L) {
            finishAutoSleep(timeoutSec)
            return
        }
        log.add(
            "AUTO",
            "Bike link down; RideService auto-sleep in ${(remainingMs + 999L) / 1000L}s if not reconnected",
        )
        sleepTimeoutJob = serviceScope.launch {
            delay(remainingMs)
            sleepTimeoutJob = null
            if (bleManager.state.value is BleState.Ready) {
                disconnectedSinceElapsed = null
                return@launch
            }
            finishAutoSleep(timeoutSec)
        }
    }

    private fun finishAutoSleep(timeoutSec: Int) {
        if (bleManager.state.value is BleState.Ready) {
            disconnectedSinceElapsed = null
            return
        }
        log.add(
            "AUTO",
            "Auto-sleep: bike still disconnected after ${timeoutSec}s; stopping RideService",
        )
        disconnectedSinceElapsed = null
        initialAutoConnectDone = false
        foregroundStarted = false
        bleManager.close()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun isBleActiveOrConnecting(state: BleState): Boolean = when (state) {
        BleState.Ready,
        BleState.Connecting,
        BleState.Discovering,
        BleState.Authenticating,
        BleState.Subscribing,
        -> true
        else -> false
    }

    private fun autoConnectIfEnabled(
        address: String?,
        reason: String,
        requireSetting: Boolean = true,
    ) {
        val normalized = address?.trim()?.takeIf { it.isNotEmpty() }?.uppercase(Locale.ROOT)
            ?: return
        if (requireSetting && !settingsStore.settings.value.autoConnectEnabled) {
            log.add("AUTO", "Auto-Connect disabled; ignoring $reason")
            return
        }
        val state = bleManager.state.value
        if (state is BleState.Ready ||
            state is BleState.Connecting ||
            state is BleState.Discovering ||
            state is BleState.Authenticating ||
            state is BleState.Subscribing ||
            state is BleState.Scanning
        ) {
            return
        }
        log.add("AUTO", "Auto-connecting to $normalized ($reason)")
        bleManager.connect(normalized, "HONDA BTU")
    }

    /** Manual connect from the UI: cancels any pending auto-sleep countdown first. */
    fun connectNow(address: String, name: String? = null) {
        val normalized = address.trim().uppercase(Locale.ROOT)
        if (normalized.isEmpty()) return
        cancelSleepTimer()
        disconnectedSinceElapsed = null
        bleManager.connect(normalized, name)
    }

    /** Called when the user enables Auto-Connect or manually asks to connect the saved bike. */
    fun connectSavedBike() {
        val address = bleManager.lastAddress.value ?: return
        cancelSleepTimer()
        disconnectedSinceElapsed = null
        autoConnectIfEnabled(address, "saved bike", requireSetting = false)
    }

    fun forgetBike() {
        val address = bleManager.lastAddress.value
        companionManager.forget(address)
        bleManager.forgetBike()
    }

    private fun maybeInitialAutoConnect() {
        if (initialAutoConnectDone) return
        initialAutoConnectDone = true
        serviceScope.launch {
            settingsStore.loaded.first { it }
            val address = bleManager.lastAddress.value
                ?: withTimeoutOrNull(3_000L) {
                    bleManager.lastAddress.filterNotNull().first()
                }
            autoConnectIfEnabled(address, "service start")
        }
    }

    private fun canSpeakAlert(): Boolean {
        val s = settingsStore.settings.value
        if (!s.spokenAlertsEnabled) return false
        if (s.speakAlertsOnlyWithHeadset && !headsetMonitor.state.value.connected) return false
        return true
    }

    private fun alertSuppressionReason(): String {
        val s = settingsStore.settings.value
        return when {
            !s.spokenAlertsEnabled -> "spoken alerts disabled"
            s.speakAlertsOnlyWithHeadset && !headsetMonitor.state.value.connected ->
                "no headset connected"
            else -> "disabled"
        }
    }

    private fun handleNotificationAlert(alert: NotificationAlert) {
        if (canSpeakAlert()) {
            announcementQueue.enqueue(
                chatKey = "${alert.packageName}|${alert.conversationTitle}",
                text = buildAnnouncementText(alert),
            )
        } else {
            log.add("TTS", "Alert not spoken (${alertSuppressionReason()})")
        }
        bleManager.forwardClusterAlert(FrameCodec.ClusterAlertKind.MESSAGE, active = true)
    }

    private fun buildAnnouncementText(alert: NotificationAlert): String {
        val sender = alert.senderTitle?.takeIf { it.isNotBlank() }
        val chat = alert.conversationTitle
        val origin = when {
            sender == null || sender.equals(chat, ignoreCase = true) ->
                "Message from $chat"
            else -> "Message from $sender in $chat"
        }
        val body = alert.messageText?.trim()?.takeIf { it.isNotEmpty() }
            ?.take(180)
        return if (body == null) origin else "$origin: $body"
    }

    private fun handleNavEvent(event: NavEvent) {
        bleManager.forwardNavigationUpdate(
            maneuver = event.maneuverText.ifBlank { event.maneuver.label },
            distanceText = event.distanceText,
            roadName = event.roadName,
        )
        bleManager.forwardClusterAlert(FrameCodec.ClusterAlertKind.NAVIGATION, active = true)
        _activeNav.value = event
        navClearJob?.cancel()
        navClearJob = serviceScope.launch {
            delay(NAV_CARD_TIMEOUT_MS)
            _activeNav.value = null
        }
        if (settingsStore.settings.value.spokenNavigationEnabled) {
            if (canSpeakAlert()) {
                announcementQueue.enqueue("maps_nav", event.spokenText)
            } else {
                log.add("TTS", "Navigation announcement skipped (${alertSuppressionReason()})")
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Always call startForeground for each startForegroundService() request.
        startForegroundInternal(bleManager.state.value.label)
        foregroundStarted = true
        if (intent?.action == ACTION_BIKE_APPEARED) {
            initialAutoConnectDone = true
            val address = intent.getStringExtra(EXTRA_DEVICE_ADDRESS) ?: bleManager.lastAddress.value
            serviceScope.launch {
                settingsStore.loaded.first { it }
                if (!settingsStore.settings.value.autoConnectEnabled) {
                    log.add("AUTO", "Auto-Connect disabled; ignoring bike presence wake")
                    if (!isBleActiveOrConnecting(bleManager.state.value)) {
                        foregroundStarted = false
                        ServiceCompat.stopForeground(
                            this@RideService,
                            ServiceCompat.STOP_FOREGROUND_REMOVE,
                        )
                        stopSelf()
                    }
                    return@launch
                }
                cancelSleepTimer()
                disconnectedSinceElapsed = null
                autoConnectIfEnabled(address, "bike presence wake")
            }
        } else {
            maybeInitialAutoConnect()
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        foregroundStarted = false
        navClearJob?.cancel()
        sleepTimeoutJob?.cancel()
        announcementQueue.close()
        headsetMonitor.close()
        mediaBridge.close()
        ttsEngine.shutdown()
        bleManager.close()
        buttonRouter.reset()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            "CBSync ride connection",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Keeps the BLE connection to the bike alive"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun startForegroundInternal(stateLabel: String) {
        val notification = buildNotification(stateLabel)
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
        )
    }

    private fun updateNotification(state: BleState) {
        if (!foregroundStarted) return
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIFICATION_ID, buildNotification(state.label))
    }

    private fun buildNotification(stateLabel: String): Notification {
        val intent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(stateLabel)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    companion object {
        const val ACTION_BIKE_APPEARED = "com.cbsync.app.action.BIKE_APPEARED"
        const val EXTRA_DEVICE_ADDRESS = "com.cbsync.app.extra.DEVICE_ADDRESS"
        private const val NAV_CARD_TIMEOUT_MS = 10 * 60 * 1000L
        private const val CHANNEL_ID = "cbsync_ride_service"
        private const val NOTIFICATION_ID = 1001
    }
}
