package com.cbsync.app.notifications

import android.app.PendingIntent
import android.app.RemoteInput
import java.util.Locale
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/** An allowed incoming messaging notification ready for TTS / bike alerting. */
data class NotificationAlert(
    val packageName: String,
    val appLabel: String,
    val conversationTitle: String,
    val senderTitle: String?,
    val messageText: String?,
    val timestamp: Long,
    val notificationKey: String,
)

/**
 * Process-wide event hub between the NotificationListenerService (producer) and RideService
 * / UI (consumers).
 */
object NotificationBus {
    private val _alerts = MutableSharedFlow<NotificationAlert>(extraBufferCapacity = 128)
    val alerts: SharedFlow<NotificationAlert> = _alerts.asSharedFlow()

    private val _navEvents = MutableSharedFlow<NavEvent>(extraBufferCapacity = 64)
    val navEvents: SharedFlow<NavEvent> = _navEvents.asSharedFlow()

    fun emitAlert(alert: NotificationAlert) {
        _alerts.tryEmit(alert)
    }

    fun emitNav(event: NavEvent) {
        _navEvents.tryEmit(event)
    }
}

/**
 * In-memory reference to a notification's direct-reply action. Session 5 Voice AI uses this to
 * reply via RemoteInput + PendingIntent without re-querying the notification shade.
 */
data class ReplyHandle(
    val notificationKey: String,
    val packageName: String,
    val chatTitle: String,
    val senderTitle: String?,
    val actionTitle: String?,
    val remoteInput: RemoteInput,
    val replyPendingIntent: PendingIntent,
    val timestamp: Long,
)

object ReplyCache {
    private const val MAX_HANDLES = 100
    private val lock = Any()
    private val handles = LinkedHashMap<String, ReplyHandle>()
    private val byKey = HashMap<String, ReplyHandle>()

    private fun cacheKey(packageName: String, chatTitle: String): String =
        "${packageName.trim().lowercase(Locale.ROOT)}|${chatTitle.trim().lowercase(Locale.ROOT)}"

    fun store(handle: ReplyHandle) {
        synchronized(lock) {
            handles[cacheKey(handle.packageName, handle.chatTitle)] = handle
            byKey[handle.notificationKey] = handle
            while (handles.size > MAX_HANDLES) {
                val oldestKey = handles.keys.firstOrNull() ?: break
                val removed = handles.remove(oldestKey)
                if (removed != null && byKey[removed.notificationKey] == removed) {
                    byKey.remove(removed.notificationKey)
                }
            }
        }
    }

    fun latestFor(packageName: String, chatTitle: String): ReplyHandle? =
        synchronized(lock) { handles[cacheKey(packageName, chatTitle)] }

    fun latestForNotification(notificationKey: String): ReplyHandle? =
        synchronized(lock) { byKey[notificationKey] }

    fun all(): List<ReplyHandle> = synchronized(lock) { handles.values.toList() }

    fun removeByNotificationKey(notificationKey: String) {
        synchronized(lock) {
            val removed = byKey.remove(notificationKey) ?: return
            val key = cacheKey(removed.packageName, removed.chatTitle)
            if (handles[key] == removed) handles.remove(key)
        }
    }

    fun clear() {
        synchronized(lock) {
            handles.clear()
            byKey.clear()
        }
    }
}
