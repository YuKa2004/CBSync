package com.cbsync.app.assistant

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import com.cbsync.app.ble.DebugLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Lightweight bridge to the phone's default voice assistant (Gemini / Google Assistant).
 *
 * Tries ACTION_VOICE_COMMAND first, falling back to ACTION_ASSIST when no activity resolves.
 * Speech is stopped/yielded briefly before launch so the assistant microphone does not hear
 * CBSync announcements. On Android 14+ background activity launches require the
 * SYSTEM_ALERT_WINDOW (Draw over other apps) special permission for reliable pocket/screen-off
 * triggering, exposed via [hasOverlayPermission] and [openOverlaySettings].
 */
class AssistantTrigger(
    context: Context,
    private val log: DebugLog,
    private val scope: CoroutineScope,
    private val stopSpeech: () -> Unit,
) {
    private val appContext = context.applicationContext

    fun hasOverlayPermission(): Boolean = Settings.canDrawOverlays(appContext)

    fun isAssistantAvailable(): Boolean =
        resolveAssistantIntent() != null

    fun trigger() {
        log.add("ASSISTANT", "Voice assistant trigger requested")
        stopSpeech()
        scope.launch {
            // Give TTS a moment to stop and release audio focus before starting the assistant.
            delay(TTS_YIELD_MS)
            if (!hasOverlayPermission()) {
                log.add(
                    "ASSISTANT",
                    "Draw-over-other-apps permission not granted; background launch may be " +
                        "blocked on Android 14/15",
                )
            }
            val intent = resolveAssistantIntent()
            if (intent == null) {
                log.add(
                    "ASSISTANT",
                    "No voice assistant activity resolved (ACTION_VOICE_COMMAND / ACTION_ASSIST)",
                )
                return@launch
            }
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { appContext.startActivity(intent) }
                .onSuccess { log.add("ASSISTANT", "Launched ${intent.action}") }
                .onFailure { error ->
                    log.add(
                        "ASSISTANT",
                        "Launch failed (${intent.action}): " +
                            (error.message ?: error.javaClass.simpleName),
                    )
                }
        }
    }

    fun openOverlaySettings() {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${appContext.packageName}"),
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { appContext.startActivity(intent) }
            .onFailure { error ->
                log.add(
                    "ASSISTANT",
                    "Unable to open draw-over-other-apps settings: " +
                        (error.message ?: error.javaClass.simpleName),
                )
            }
    }

    private fun resolveAssistantIntent(): Intent? {
        val candidates = listOf(
            Intent(Intent.ACTION_VOICE_COMMAND),
            Intent(Intent.ACTION_ASSIST),
        )
        val pm = appContext.packageManager
        for (intent in candidates) {
            val matches = runCatching {
                pm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
            }.getOrDefault(emptyList())
            if (matches.isNotEmpty()) return intent
        }
        return null
    }

    private companion object {
        const val TTS_YIELD_MS = 150L
    }
}
