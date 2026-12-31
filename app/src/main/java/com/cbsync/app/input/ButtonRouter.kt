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
 * The bike sends one byte per press and auto-repeats while a button is held.
 * - Buttons with no double-tap action mapped emit SHORT_PRESS immediately on arrival (no wait),
 *   while still merging auto-repeat bursts for LONG_PRESS detection.
 * - Buttons with a double-tap action wait a tight [doubleTapWindowMs] (250 ms) for a second
 *   press; one burst finalizes as SHORT_PRESS, two or more as DOUBLE_TAP.
 * - A hold (repeat reaching the long-press threshold) emits LONG_PRESS once; further repeats are
 *   ignored until the burst ends.
 */
class ButtonRouter(
    private val scope: CoroutineScope,
    private val longPressMs: Long = 650L,
    private val repeatGapMaxMs: Long = 450L,
    private val doubleTapWindowMs: Long = 250L,
    private val hasDoubleTapAction: (ButtonCode) -> Boolean = { GestureMapping.hasDoubleTapAction(it) },
) {
    private data class Burst(
        val raw: Int,
        val button: ButtonCode,
        val firstAt: Long,
        var lastAt: Long,
        var count: Int,
        var shortEmitted: Boolean,
        var longEmitted: Boolean,
        val hasDoubleTap: Boolean,
        var timerJob: Job?,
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
            var existing = activeBursts[raw]
            if (existing != null) {
                val sinceLast = now - existing.lastAt
                if (sinceLast > repeatGapMaxMs) {
                    existing.timerJob?.cancel()
                    activeBursts.remove(raw)
                    existing = null
                } else if (existing.hasDoubleTap && !existing.shortEmitted &&
                    !existing.longEmitted && sinceLast >= doubleTapWindowMs
                ) {
                    // The pending double-tap window already elapsed before its timer ran;
                    // finalize the previous burst and treat this opcode as a new press.
                    existing.shortEmitted = true
                    existing.timerJob?.cancel()
                    activeBursts.remove(raw)
                    val gesture = if (existing.count >= 2) {
                        ButtonGesture.DOUBLE_TAP
                    } else {
                        ButtonGesture.SHORT_PRESS
                    }
                    emissions += event(existing, gesture)
                    existing = null
                }
            }

            if (existing != null) {
                existing.lastAt = now
                existing.count += 1
                if (!existing.longEmitted && shouldEmitLong(existing, now)) {
                    existing.longEmitted = true
                    existing.timerJob?.cancel()
                    existing.timerJob = scheduleCleanup(raw)
                    emissions += event(existing, ButtonGesture.LONG_PRESS)
                } else if (existing.hasDoubleTap && !existing.shortEmitted && !existing.longEmitted) {
                    existing.timerJob?.cancel()
                    existing.timerJob = scheduleDoubleTapDecision(raw)
                } else {
                    existing.timerJob?.cancel()
                    existing.timerJob = scheduleCleanup(raw)
                }
            } else {
                val doubleTapMapped = hasDoubleTapAction(button)
                val burst = Burst(
                    raw = raw,
                    button = button,
                    firstAt = now,
                    lastAt = now,
                    count = 1,
                    shortEmitted = !doubleTapMapped,
                    longEmitted = false,
                    hasDoubleTap = doubleTapMapped,
                    timerJob = null,
                )
                activeBursts[raw] = burst
                if (doubleTapMapped) {
                    burst.timerJob = scheduleDoubleTapDecision(raw)
                } else {
                    // No double-tap action mapped: fire short press immediately on arrival.
                    emissions += event(burst, ButtonGesture.SHORT_PRESS)
                    burst.timerJob = scheduleCleanup(raw)
                }
            }
        }

        emissions.forEach { _events.tryEmit(it) }
    }

    private fun shouldEmitLong(burst: Burst, now: Long): Boolean =
        burst.count >= 3 || now - burst.firstAt >= longPressMs

    private fun scheduleDoubleTapDecision(raw: Int): Job = scope.launch {
        delay(doubleTapWindowMs)
        val emissions = mutableListOf<ButtonGestureEvent>()
        synchronized(lock) {
            val burst = activeBursts[raw] ?: return@synchronized
            val idleFor = SystemClock.elapsedRealtime() - burst.lastAt
            if (idleFor < doubleTapWindowMs) {
                burst.timerJob = scheduleDoubleTapDecision(raw)
                return@synchronized
            }
            burst.timerJob = null
            if (!burst.longEmitted && !burst.shortEmitted) {
                burst.shortEmitted = true
                val gesture = if (burst.count >= 2) {
                    ButtonGesture.DOUBLE_TAP
                } else {
                    ButtonGesture.SHORT_PRESS
                }
                emissions += event(burst, gesture)
            }
            activeBursts.remove(raw)
        }
        emissions.forEach { _events.tryEmit(it) }
    }

    private fun scheduleCleanup(raw: Int): Job = scope.launch {
        delay(repeatGapMaxMs)
        synchronized(lock) {
            val burst = activeBursts[raw] ?: return@synchronized
            val idleFor = SystemClock.elapsedRealtime() - burst.lastAt
            if (idleFor < repeatGapMaxMs) {
                burst.timerJob = scheduleCleanup(raw)
                return@synchronized
            }
            burst.timerJob = null
            activeBursts.remove(raw)
        }
    }

    private fun event(burst: Burst, gesture: ButtonGesture): ButtonGestureEvent =
        ButtonGestureEvent(
            button = burst.button,
            gesture = gesture,
            rawOpcode = burst.raw,
            timestamp = System.currentTimeMillis(),
        )

    fun reset() {
        synchronized(lock) {
            activeBursts.values.forEach { it.timerJob?.cancel() }
            activeBursts.clear()
        }
    }
}
