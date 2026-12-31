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
import com.cbsync.app.ble.BleManager
import com.cbsync.app.ble.BleState
import com.cbsync.app.ble.DebugLog
import com.cbsync.app.ble.VehicleInfoRepository
import com.cbsync.app.data.SecureStore
import com.cbsync.app.input.ButtonRouter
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
        log = DebugLog()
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
            }
        }
        serviceScope.launch {
            bleManager.state.collect { state ->
                updateNotification(state)
            }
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
