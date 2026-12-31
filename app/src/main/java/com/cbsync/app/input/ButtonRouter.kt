package com.cbsync.app.input

import android.os.SystemClock
import com.cbsync.app.ble.FrameCodec
import com.cbsync.app.ble.FrameCodec.ButtonCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch

enum class ButtonGesture(val label: String) {
    SHORT_PRESS("short press"),
    LONG_PRESS("long press"),
    DOUBLE_TAP("double tap"),
}

data class ButtonGestureEvent(
    val button: ButtonCode,
    val gesture: ButtonGesture,
    val rawOpcode: Int,
    val timestamp: Long,
)

/**
 * Turns the raw one-byte button notifications (0x01..0x0A) into gestures.
 *
 * The bike sends one byte per press and auto-repeats while a button is held (~0.2-0.4 s).
 * - One burst -> SHORT_PRESS after the release-silence window.
 * - Two bursts merged within the repeat gap -> DOUBLE_TAP (a hold produces a third repeat,
 *   or lasts past longPressMs -> LONG_PRESS).
 * - A held button emits LONG_PRESS once as soon as it is recognized; further repeats are ignored.
 */
class ButtonRouter(
    private val scope: CoroutineScope,
    private val longPressMs: Long = 650L,
    private val repeatGapMaxMs: Long = 450L,
    private val releaseSilenceMs: Long = 500L,
) {
    private data class Burst(
        val raw: Int,
        val button: ButtonCode,
        val firstAt: Long,
        var lastAt: Long,
        var count: Int,
        var longEmitted: Boolean,
        var releaseJob: Job?,
    )

    private val _events = MutableSharedFlow<ButtonGestureEvent>(extraBufferCapacity = 32)
    val events: SharedFlow<ButtonGestureEvent> = _events.asSharedFlow()

    private val lock = Any()
    private val activeBursts = mutableMapOf<Int, Burst>()

    fun onRawOpcode(raw: Int) {
        val button = FrameCodec.decodeButton(raw) ?: return
        val now = SystemClock.elapsedRealtime()
        val emissions = mutableListOf<ButtonGestureEvent>()

        synchronized(lock) {
            val existing = activeBursts[raw]
            if (existing != null && now - existing.lastAt <= repeatGapMaxMs) {
                existing.lastAt = now
                existing.count += 1
                existing.releaseJob?.cancel()
                if (!existing.longEmitted && (existing.count >= 3 || now - existing.firstAt >= longPressMs)) {
                    existing.longEmitted = true
                    emissions += ButtonGestureEvent(
                        button = button,
                        gesture = ButtonGesture.LONG_PRESS,
                        rawOpcode = raw,
                        timestamp = System.currentTimeMillis(),
                    )
                }
                existing.releaseJob = scheduleRelease(raw)
            } else {
                if (existing != null) {
                    finalizeBurstLocked(existing, emissions)
                    activeBursts.remove(raw)
                }
                val burst = Burst(
                    raw = raw,
                    button = button,
                    firstAt = now,
                    lastAt = now,
                    count = 1,
                    longEmitted = false,
                    releaseJob = null,
                )
                activeBursts[raw] = burst
                burst.releaseJob = scheduleRelease(raw)
            }
        }

        emissions.forEach { _events.tryEmit(it) }
    }

    private fun scheduleRelease(raw: Int): Job = scope.launch {
        delay(releaseSilenceMs)
        val emissions = mutableListOf<ButtonGestureEvent>()
        synchronized(lock) {
            val burst = activeBursts[raw] ?: return@synchronized
            val idleFor = SystemClock.elapsedRealtime() - burst.lastAt
            if (idleFor + 10 < releaseSilenceMs) {
                // A newer notification rescheduled a fresh timer; let that timer finish.
                return@synchronized
            }
            burst.releaseJob = null
            finalizeBurstLocked(burst, emissions)
            activeBursts.remove(raw)
        }
        emissions.forEach { _events.tryEmit(it) }
    }

    private fun finalizeBurstLocked(burst: Burst, out: MutableList<ButtonGestureEvent>) {
        burst.releaseJob?.cancel()
        burst.releaseJob = null
        if (burst.longEmitted) return
        val gesture = when {
            burst.count >= 2 -> ButtonGesture.DOUBLE_TAP
            else -> ButtonGesture.SHORT_PRESS
        }
        out += ButtonGestureEvent(
            button = burst.button,
            gesture = gesture,
            rawOpcode = burst.raw,
            timestamp = System.currentTimeMillis(),
        )
    }

    fun reset() {
        synchronized(lock) {
            activeBursts.values.forEach { it.releaseJob?.cancel() }
            activeBursts.clear()
        }
    }
}
