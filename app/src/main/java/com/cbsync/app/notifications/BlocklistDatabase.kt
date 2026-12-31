package com.cbsync.app.notifications

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Delete
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/** How a blocked chat/group name is compared against incoming notification titles. */
enum class ChatMatchType(val label: String) {
    EXACT("Exact"),
    CONTAINS("Contains"),
}

/**
 * Per-app monitoring rule. `enabled = false` means the app is blocked (notifications dropped).
 */
@Entity(tableName = "app_rules")
data class AppRuleEntity(
    @PrimaryKey val packageName: String,
    val label: String,
    val enabled: Boolean = true,
)

/**
 * Blocked chat/group rule. An empty [packageName] applies to all monitored apps.
 * Matching is case-insensitive against EXTRA_CONVERSATION_TITLE / EXTRA_TITLE / sender title.
 */
@Entity(
    tableName = "blocked_chats",
    indices = [
        Index(
            value = ["packageName", "conversationName", "matchType"],
            unique = true,
        ),
    ],
)
data class BlockedChatEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val packageName: String = "",
    val conversationName: String,
    val matchType: String = ChatMatchType.EXACT.name,
)

/**
 * Bounded rolling buffer of recent incoming messaging notifications.
 * Deliberately stores no message body, only metadata for the one-tap block picker.
 */
@Entity(tableName = "recent_notifications")
data class RecentNotificationEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val packageName: String,
    val conversationTitle: String,
    val timestamp: Long,
)

@Dao
interface BlocklistDao {
    @Query("SELECT * FROM app_rules ORDER BY label COLLATE NOCASE")
    fun observeAppRules(): Flow<List<AppRuleEntity>>

    @Query("SELECT * FROM blocked_chats ORDER BY conversationName COLLATE NOCASE")
    fun observeBlockedChats(): Flow<List<BlockedChatEntity>>

    @Query("SELECT * FROM recent_notifications ORDER BY timestamp DESC LIMIT 30")
    fun observeRecentNotifications(): Flow<List<RecentNotificationEntity>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertApps(apps: List<AppRuleEntity>)

    @Query("SELECT * FROM app_rules WHERE packageName = :packageName LIMIT 1")
    suspend fun getApp(packageName: String): AppRuleEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertApp(app: AppRuleEntity)

    @Query("UPDATE app_rules SET enabled = :enabled WHERE packageName = :packageName")
    suspend fun setAppEnabled(packageName: String, enabled: Boolean)

    @Query("SELECT * FROM blocked_chats")
    suspend fun blockedChatsOnce(): List<BlockedChatEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBlockedChat(rule: BlockedChatEntity): Long

    @Delete
    suspend fun deleteBlockedChat(rule: BlockedChatEntity)

    @Query("DELETE FROM blocked_chats WHERE id = :id")
    suspend fun deleteBlockedChatById(id: Long)

    @Query("SELECT * FROM recent_notifications WHERE id = :id LIMIT 1")
    suspend fun getRecentById(id: Long): RecentNotificationEntity?

    @Insert
    suspend fun insertRecent(item: RecentNotificationEntity): Long

    @Query(
        "DELETE FROM recent_notifications " +
            "WHERE packageName = :packageName AND conversationTitle = :title",
    )
    suspend fun deleteRecentByTitle(packageName: String, title: String)

    @Query("SELECT id FROM recent_notifications ORDER BY timestamp DESC LIMIT -1 OFFSET 30")
    suspend fun recentIdsBeyondLimit(): List<Long>

    @Query("DELETE FROM recent_notifications WHERE id IN (:ids)")
    suspend fun deleteRecentByIds(ids: List<Long>)

    @Query("DELETE FROM recent_notifications")
    suspend fun clearRecent()

    @Transaction
    suspend fun recordRecent(item: RecentNotificationEntity) {
        deleteRecentByTitle(item.packageName, item.conversationTitle)
        insertRecent(item)
        val stale = recentIdsBeyondLimit()
        if (stale.isNotEmpty()) deleteRecentByIds(stale)
    }
}

@Database(
    entities = [AppRuleEntity::class, BlockedChatEntity::class, RecentNotificationEntity::class],
    version = 1,
    exportSchema = false,
)
abstract class BlocklistDatabase : RoomDatabase() {
    abstract fun blocklistDao(): BlocklistDao

    companion object {
        @Volatile
        private var instance: BlocklistDatabase? = null

        fun getInstance(context: Context): BlocklistDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    BlocklistDatabase::class.java,
                    "blocklist.db",
                ).build().also { instance = it }
            }
    }
}
