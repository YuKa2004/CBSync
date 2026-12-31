package com.cbsync.app.notifications

import android.app.Notification
import android.app.RemoteInput
import android.content.Context
import android.service.notification.StatusBarNotification
import com.cbsync.app.ble.DebugLog
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Filters incoming notifications, enforces the Room-backed blocklist, records a metadata-only
 * recent-notification buffer, caches reply actions in memory and emits allowed alerts/nav events.
 */
class NotificationProcessor(
    context: Context,
    private val blocklistStore: BlocklistStore,
    private val log: DebugLog = DebugLog.shared,
) {
    private val appContext = context.applicationContext
    private val mutex = Mutex()
    private val seenSignatures = LinkedHashMap<String, String>()
    private var lastMapsSignature: String? = null

    suspend fun processPosted(sbn: StatusBarNotification) = mutex.withLock {
        val packageName = sbn.packageName ?: return@withLock
        if (packageName == MapsNavParser.GOOGLE_MAPS_PACKAGE) {
            handleMapsNotification(sbn)
            return@withLock
        }
        // Never announce our own notifications.
        if (packageName == appContext.packageName) return@withLock

        val notification = sbn.notification ?: return@withLock
        val flags = notification.flags
        if (flags and Notification.FLAG_ONGOING_EVENT != 0) return@withLock
        if (flags and Notification.FLAG_GROUP_SUMMARY != 0) return@withLock

        val extracted = extractContent(sbn, notification) ?: return@withLock
        val candidates = extracted.matchTitles
        if (candidates.isEmpty()) return@withLock

        // App-level and per-chat/group blocklist checks (silent drop).
        if (!blocklistStore.isAppEnabled(packageName)) {
            ReplyCache.removeByNotificationKey(sbn.key)
            seenSignatures.remove(sbn.key)
            log.add("NOTIF", "Dropped notification from disabled app ($packageName)")
            return@withLock
        }
        if (blocklistStore.isChatBlocked(packageName, candidates)) {
            ReplyCache.removeByNotificationKey(sbn.key)
            seenSignatures.remove(sbn.key)
            log.add("NOTIF", "Dropped notification blocked by chat/group rule ($packageName)")
            return@withLock
        }

        // Skip duplicate updates with identical visible content.
        val signature = listOf(
            extracted.displayTitle,
            extracted.senderTitle.orEmpty(),
            extracted.messageText.orEmpty(),
        ).joinToString("|")
        val previous = seenSignatures[sbn.key]
        if (previous == signature) return@withLock
        if (seenSignatures.size > 300) seenSignatures.clear()
        seenSignatures[sbn.key] = signature

        val timestamp = sbn.postTime.takeIf { it > 0 } ?: System.currentTimeMillis()
        blocklistStore.recordRecentNotification(
            packageName = packageName,
            conversationTitle = extracted.displayTitle,
            timestamp = timestamp,
        )
        cacheReplyAction(sbn, notification, packageName, extracted)

        val appLabel = resolveAppLabel(packageName)
        log.add(
            "NOTIF",
            "Allowed message from $appLabel / ${extracted.displayTitle}" +
                (extracted.senderTitle?.takeIf { it != extracted.displayTitle }
                    ?.let { " (sender: $it)" } ?: ""),
        )
        NotificationBus.emitAlert(
            NotificationAlert(
                packageName = packageName,
                appLabel = appLabel,
                conversationTitle = extracted.displayTitle,
                senderTitle = extracted.senderTitle,
                messageText = extracted.messageText,
                timestamp = timestamp,
                notificationKey = sbn.key,
            ),
        )
    }

    suspend fun processRemoved(sbn: StatusBarNotification?) {
        if (sbn == null) return
        ReplyCache.removeByNotificationKey(sbn.key)
        if (sbn.packageName == MapsNavParser.GOOGLE_MAPS_PACKAGE) {
            mutex.withLock {
                lastMapsSignature = null
                log.add("MAPS", "Navigation notification removed")
            }
        }
    }

    private fun handleMapsNotification(sbn: StatusBarNotification) {
        val event = MapsNavParser.parse(sbn) ?: return
        if (event.signature == lastMapsSignature) return
        lastMapsSignature = event.signature
        log.add(
            "MAPS",
            "maneuver=${event.maneuver.name} instruction=\"${event.maneuverText}\" " +
                "road=${event.roadName ?: "—"} distance=${event.distanceText ?: "—"}" +
                (event.distanceMeters?.let { " (${it} m)" } ?: ""),
        )
        NotificationBus.emitNav(event)
    }

    private fun extractContent(
        sbn: StatusBarNotification,
        notification: Notification,
    ): ExtractedNotification? {
        val extras = notification.extras ?: return null

        @Suppress("DEPRECATION")
        val rawMessages = extras.getParcelableArray(Notification.EXTRA_MESSAGES)
        val messages = runCatching {
            Notification.MessagingStyle.Message.getMessagesFromBundleArray(rawMessages)
        }.getOrNull().orEmpty()
        val lastMessage = messages.lastOrNull()

        val conversationTitle = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)
            ?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)
            ?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        val senderFromMessage = lastMessage?.senderPerson?.name?.toString()?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: lastMessage?.sender?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        val text = lastMessage?.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            ?: extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim()
                ?.takeIf { it.isNotEmpty() }
            ?: extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim()
                ?.takeIf { it.isNotEmpty() }
            ?: extras.getCharSequence(Notification.EXTRA_SUMMARY_TEXT)?.toString()?.trim()
                ?.takeIf { it.isNotEmpty() }

        val displayTitle = conversationTitle
            ?: title
            ?: senderFromMessage
            ?: return null
        val senderTitle = senderFromMessage ?: title?.takeIf { it != displayTitle }
        val matchTitles = listOfNotNull(
            conversationTitle,
            title,
            senderFromMessage,
        ).map { it.trim() }.filter { it.isNotEmpty() }.distinct()

        return ExtractedNotification(
            displayTitle = displayTitle,
            senderTitle = senderTitle,
            messageText = text,
            matchTitles = matchTitles,
        )
    }

    private fun cacheReplyAction(
        sbn: StatusBarNotification,
        notification: Notification,
        packageName: String,
        extracted: ExtractedNotification,
    ) {
        val actions = notification.actions ?: return
        for (action in actions) {
            val remoteInputs = action.remoteInputs ?: continue
            if (remoteInputs.isEmpty()) continue
            val pendingIntent = action.actionIntent ?: continue
            val remoteInput: RemoteInput = remoteInputs.firstOrNull { it.allowFreeFormInput }
                ?: remoteInputs.first()
            ReplyCache.store(
                ReplyHandle(
                    notificationKey = sbn.key,
                    packageName = packageName,
                    chatTitle = extracted.displayTitle,
                    senderTitle = extracted.senderTitle,
                    actionTitle = action.title?.toString(),
                    remoteInput = remoteInput,
                    replyPendingIntent = pendingIntent,
                    timestamp = sbn.postTime.takeIf { it > 0 } ?: System.currentTimeMillis(),
                ),
            )
            return
        }
    }

    private fun resolveAppLabel(packageName: String): String {
        val pm = appContext.packageManager
        return runCatching {
            val info = pm.getApplicationInfo(packageName, 0)
            pm.getApplicationLabel(info).toString()
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: packageName
    }

    private data class ExtractedNotification(
        val displayTitle: String,
        val senderTitle: String?,
        val messageText: String?,
        val matchTitles: List<String>,
    )
}
