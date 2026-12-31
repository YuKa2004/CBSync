package com.cbsync.app.notifications

import android.os.SystemClock
import com.cbsync.app.ble.DebugLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Serializes spoken announcements and applies a global + per-chat cooldown so rapid-fire
 * messages cannot spam the rider. Suppressed announcements are logged without message bodies.
 */
class NotificationAnnouncementQueue(
    private val scope: CoroutineScope,
    private val speak: (String) -> Unit,
    private val log: DebugLog,
    private val globalCooldownMs: Long = 4_000L,
    private val chatCooldownMs: Long = 12_000L,
) {
    private data class Request(val chatKey: String, val text: String)

    private val channel = Channel<Request>(Channel.UNLIMITED)
    private val lastGlobalAt = HashMap<String, Long>()
    private val lastChatAt = HashMap<String, Long>()
    private var consumer: Job? = null

    init {
        consumer = scope.launch {
            for (request in channel) {
                if (!isActive) break
                val now = SystemClock.elapsedRealtime()
                val lastGlobal = lastGlobalAt[""] ?: Long.MIN_VALUE
                val lastChat = lastChatAt[request.chatKey] ?: Long.MIN_VALUE
                val globalElapsed = now - lastGlobal
                val chatElapsed = now - lastChat
                if (lastGlobal != Long.MIN_VALUE && globalElapsed < globalCooldownMs) {
                    log.add("TTS", "Announcement suppressed (cooldown, ${globalCooldownMs - globalElapsed} ms left)")
                    continue
                }
                if (lastChat != Long.MIN_VALUE && chatElapsed < chatCooldownMs) {
                    log.add("TTS", "Announcement suppressed (same chat cooldown)")
                    continue
                }
                lastGlobalAt[""] = now
                lastChatAt[request.chatKey] = now
                speak(request.text)
            }
        }
    }

    fun enqueue(chatKey: String, text: String) {
        if (text.isBlank()) return
        channel.trySend(Request(chatKey, text))
    }

    fun close() {
        consumer?.cancel()
        channel.close()
    }
}
