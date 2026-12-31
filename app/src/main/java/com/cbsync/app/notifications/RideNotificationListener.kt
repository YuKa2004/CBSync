package com.cbsync.app.notifications

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.cbsync.app.ble.DebugLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Single NotificationListenerService for CBSync.
 *
 * Also serves as the permission anchor required by MediaSessionManager.getActiveSessions()
 * for MediaBridge, replacing the Session 3 empty MediaSessionAccessService.
 */
class RideNotificationListener : NotificationListenerService() {
    private val listenerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val log = DebugLog.shared
    private lateinit var store: BlocklistStore
    private lateinit var processor: NotificationProcessor

    override fun onCreate() {
        super.onCreate()
        store = BlocklistStore.get(applicationContext)
        processor = NotificationProcessor(applicationContext, store, log)
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        log.add("NOTIF", "Notification listener connected")
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        log.add("NOTIF", "Notification listener disconnected")
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        listenerScope.launch {
            runCatching { processor.processPosted(sbn) }
                .onFailure { log.add("NOTIF", "Processing failed: ${it.message ?: it.javaClass.simpleName}") }
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn == null) return
        listenerScope.launch {
            runCatching { processor.processRemoved(sbn) }
        }
    }

    override fun onDestroy() {
        listenerScope.cancel()
        super.onDestroy()
    }
}
