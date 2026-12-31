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
import com.cbsync.app.data.SecureStore
import com.cbsync.app.data.SettingsStore
import com.cbsync.app.input.ButtonRouter
import com.cbsync.app.input.GestureAction
import com.cbsync.app.input.GestureMapping
import com.cbsync.app.media.MediaAppSelector
import com.cbsync.app.media.MediaBridge
import com.cbsync.app.media.TtsEngine
import com.cbsync.app.notifications.BlocklistStore
import com.cbsync.app.notifications.NotificationAlert
import com.cbsync.app.notifications.NotificationAnnouncementQueue
import com.cbsync.app.notifications.NotificationBus
import com.cbsync.app.notifications.NavEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Foreground service that owns the BLE connection and input routing so scanning and logging
 * continue while the UI is backgrounded. Later sessions extend this with media/notifications/voice.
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
    private lateinit var announcementQueue: NotificationAnnouncementQueue

    val phoneMode: StateFlow<com.cbsync.app.ble.PhoneMode>
        get() = bleManager.phoneMode

    private val binder = LocalBinder()
    @Volatile
    private var foregroundStarted = false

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
                updateNotification(state)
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
    }

    private fun handleNotificationAlert(alert: NotificationAlert) {
        announcementQueue.enqueue(
            chatKey = "${alert.packageName}|${alert.conversationTitle}",
            text = buildAnnouncementText(alert),
        )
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
        if (settingsStore.settings.value.spokenNavigationEnabled) {
            announcementQueue.enqueue("maps_nav", event.spokenText)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Always call startForeground for each startForegroundService() request.
        startForegroundInternal(bleManager.state.value.label)
        foregroundStarted = true
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        announcementQueue.close()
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
        private const val CHANNEL_ID = "cbsync_ride_service"
        private const val NOTIFICATION_ID = 1001
    }
}
