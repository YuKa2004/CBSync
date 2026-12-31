package com.cbsync.app.notifications

import android.content.Context
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Single source of truth for notification filtering rules and the bounded recent-notification
 * picker. Backed by Room ([BlocklistDatabase]) and shared process-wide between the
 * NotificationListenerService and the UI / RideService.
 */
class BlocklistStore private constructor(context: Context) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val dao = BlocklistDatabase.getInstance(appContext).blocklistDao()

    private val seedJob = scope.launch { dao.insertApps(DEFAULT_APPS) }

    val appRules: StateFlow<List<AppRuleEntity>> = dao.observeAppRules()
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    val blockedChats: StateFlow<List<BlockedChatEntity>> = dao.observeBlockedChats()
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    val recentNotifications: StateFlow<List<RecentNotificationEntity>> =
        dao.observeRecentNotifications()
            .stateIn(scope, SharingStarted.Eagerly, emptyList())

    suspend fun awaitSeed() {
        seedJob.join()
    }

    suspend fun isAppEnabled(packageName: String): Boolean {
        awaitSeed()
        return dao.getApp(packageName)?.enabled == true
    }

    /**
     * Case-insensitive match against any of the candidate chat/group/sender titles.
     * A rule with an empty package scope applies to every monitored app.
     */
    suspend fun isChatBlocked(packageName: String, titles: Collection<String>): Boolean {
        awaitSeed()
        val normalizedTitles = titles.map { it.trim() }.filter { it.isNotEmpty() }
        if (normalizedTitles.isEmpty()) return false
        val rules = dao.blockedChatsOnce()
        return rules.any { rule ->
            (rule.packageName.isEmpty() || rule.packageName == packageName) &&
                normalizedTitles.any { title -> rule.matches(title) }
        }
    }

    suspend fun setAppEnabled(packageName: String, enabled: Boolean) {
        awaitSeed()
        dao.setAppEnabled(packageName, enabled)
    }

    /** Adds a user-selected app (package name) to the monitored list and enables it. */
    suspend fun addApp(packageName: String): Boolean {
        val pkg = packageName.trim()
        if (pkg.isEmpty()) return false
        awaitSeed()
        val existing = dao.getApp(pkg)
        val label = existing?.label?.takeIf { it.isNotBlank() } ?: resolveLabel(pkg)
        dao.upsertApp(AppRuleEntity(packageName = pkg, label = label, enabled = true))
        return true
    }

    suspend fun addBlockedChat(
        conversationName: String,
        packageName: String = "",
        matchType: ChatMatchType = ChatMatchType.EXACT,
    ): Boolean {
        val name = conversationName.trim()
        if (name.isEmpty()) return false
        awaitSeed()
        val pkg = packageName.trim()
        val duplicate = dao.blockedChatsOnce().any { rule ->
            rule.packageName == pkg &&
                rule.matchType == matchType.name &&
                rule.conversationName.equals(name, ignoreCase = true)
        }
        if (duplicate) return false
        dao.insertBlockedChat(
            BlockedChatEntity(
                packageName = pkg,
                conversationName = name,
                matchType = matchType.name,
            ),
        )
        return true
    }

    suspend fun deleteBlockedChat(id: Long) {
        dao.deleteBlockedChatById(id)
    }

    /** Stores metadata only (never the message body) and keeps the last 30 entries. */
    suspend fun recordRecentNotification(
        packageName: String,
        conversationTitle: String,
        timestamp: Long = System.currentTimeMillis(),
    ) {
        val title = conversationTitle.trim()
        if (title.isEmpty()) return
        awaitSeed()
        dao.recordRecent(RecentNotificationEntity(
            packageName = packageName,
            conversationTitle = title,
            timestamp = timestamp,
        ))
    }

    suspend fun clearRecentNotifications() {
        dao.clearRecent()
    }

    private fun resolveLabel(packageName: String): String {
        val pm = appContext.packageManager
        return runCatching {
            val info = pm.getApplicationInfo(packageName, 0)
            pm.getApplicationLabel(info).toString()
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: packageName
    }

    companion object {
        const val GLOBAL_PACKAGE = ""
        const val PACKAGE_WHATSAPP = "com.whatsapp"
        const val PACKAGE_DISCORD = "com.discord"

        val DEFAULT_APPS: List<AppRuleEntity> = listOf(
            AppRuleEntity(PACKAGE_WHATSAPP, "WhatsApp", enabled = true),
            AppRuleEntity(PACKAGE_DISCORD, "Discord", enabled = true),
        )

        @Volatile
        private var instance: BlocklistStore? = null

        fun get(context: Context): BlocklistStore =
            instance ?: synchronized(this) {
                instance ?: BlocklistStore(context).also { instance = it }
            }
    }
}

fun BlockedChatEntity.matches(title: String): Boolean {
    val target = title.trim()
    if (target.isEmpty()) return false
    val matched = when (runCatching { ChatMatchType.valueOf(matchType) }
        .getOrDefault(ChatMatchType.EXACT)) {
        ChatMatchType.EXACT -> conversationName.trim().equals(target, ignoreCase = true)
        ChatMatchType.CONTAINS ->
            target.lowercase(Locale.ROOT).contains(conversationName.trim().lowercase(Locale.ROOT))
    }
    return matched
}

fun BlockedChatEntity.matchTypeEnum(): ChatMatchType =
    runCatching { ChatMatchType.valueOf(matchType) }.getOrDefault(ChatMatchType.EXACT)
