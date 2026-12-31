package com.cbsync.app.input

enum class GestureAction(val description: String) {
    PLAY_PAUSE("Play / Pause"),
    NEXT_TRACK("Next track"),
    PREVIOUS_TRACK("Previous track"),
    VOLUME_UP("Volume up"),
    VOLUME_DOWN("Volume down"),
    VOLUME_MUTE("Toggle mute"),
    SPEAK_TEST("Speak test announcement"),
    STOP_ANNOUNCEMENT("Stop announcement"),
    STOP_TTS_OR_MUTE("Stop TTS / Mute"),
    TRIGGER_ASSISTANT("Trigger voice assistant"),
    NONE("No action"),
}

data class GestureMapRow(
    val control: String,
    val short: GestureAction,
    val double: GestureAction,
    val long: GestureAction,
)

/**
 * Routing table from handlebar gestures to media/TTS/assistant actions. The same table is
 * shown in Settings so the user can see exactly what each gesture does.
 */
object GestureMapping {
    val rows: List<GestureMapRow> = listOf(
        GestureMapRow(
            control = "Select",
            short = GestureAction.PLAY_PAUSE,
            double = GestureAction.NEXT_TRACK,
            long = GestureAction.TRIGGER_ASSISTANT,
        ),
        GestureMapRow(
            control = "Up",
            short = GestureAction.VOLUME_UP,
            double = GestureAction.NEXT_TRACK,
            long = GestureAction.VOLUME_UP,
        ),
        GestureMapRow(
            control = "Back",
            short = GestureAction.STOP_TTS_OR_MUTE,
            double = GestureAction.PLAY_PAUSE,
            long = GestureAction.STOP_ANNOUNCEMENT,
        ),
        GestureMapRow(
            control = "Down",
            short = GestureAction.VOLUME_DOWN,
            double = GestureAction.PREVIOUS_TRACK,
            long = GestureAction.VOLUME_MUTE,
        ),
        GestureMapRow(
            control = "Previous (bike)",
            short = GestureAction.PREVIOUS_TRACK,
            double = GestureAction.VOLUME_DOWN,
            long = GestureAction.STOP_ANNOUNCEMENT,
        ),
        GestureMapRow(
            control = "Next (bike)",
            short = GestureAction.NEXT_TRACK,
            double = GestureAction.VOLUME_UP,
            long = GestureAction.VOLUME_MUTE,
        ),
        GestureMapRow(
            control = "Volume Mute (bike)",
            short = GestureAction.VOLUME_MUTE,
            double = GestureAction.PLAY_PAUSE,
            long = GestureAction.VOLUME_MUTE,
        ),
    )

    fun actionFor(button: com.cbsync.app.ble.FrameCodec.ButtonCode, gesture: ButtonGesture): GestureAction =
        when (button) {
            com.cbsync.app.ble.FrameCodec.ButtonCode.SELECT -> when (gesture) {
                ButtonGesture.SHORT_PRESS -> GestureAction.PLAY_PAUSE
                ButtonGesture.DOUBLE_TAP -> GestureAction.NEXT_TRACK
                ButtonGesture.LONG_PRESS -> GestureAction.TRIGGER_ASSISTANT
            }
            com.cbsync.app.ble.FrameCodec.ButtonCode.VOLUME_UP -> when (gesture) {
                ButtonGesture.SHORT_PRESS -> GestureAction.VOLUME_UP
                ButtonGesture.DOUBLE_TAP -> GestureAction.NEXT_TRACK
                ButtonGesture.LONG_PRESS -> GestureAction.VOLUME_UP
            }
            com.cbsync.app.ble.FrameCodec.ButtonCode.VOLUME_DOWN -> when (gesture) {
                ButtonGesture.SHORT_PRESS -> GestureAction.VOLUME_DOWN
                ButtonGesture.DOUBLE_TAP -> GestureAction.PREVIOUS_TRACK
                ButtonGesture.LONG_PRESS -> GestureAction.VOLUME_MUTE
            }
            com.cbsync.app.ble.FrameCodec.ButtonCode.BACK -> when (gesture) {
                ButtonGesture.SHORT_PRESS -> GestureAction.STOP_TTS_OR_MUTE
                ButtonGesture.DOUBLE_TAP -> GestureAction.PLAY_PAUSE
                ButtonGesture.LONG_PRESS -> GestureAction.STOP_ANNOUNCEMENT
            }
            com.cbsync.app.ble.FrameCodec.ButtonCode.PREVIOUS -> when (gesture) {
                ButtonGesture.SHORT_PRESS -> GestureAction.PREVIOUS_TRACK
                ButtonGesture.DOUBLE_TAP -> GestureAction.VOLUME_DOWN
                ButtonGesture.LONG_PRESS -> GestureAction.STOP_ANNOUNCEMENT
            }
            com.cbsync.app.ble.FrameCodec.ButtonCode.NEXT -> when (gesture) {
                ButtonGesture.SHORT_PRESS -> GestureAction.NEXT_TRACK
                ButtonGesture.DOUBLE_TAP -> GestureAction.VOLUME_UP
                ButtonGesture.LONG_PRESS -> GestureAction.VOLUME_MUTE
            }
            com.cbsync.app.ble.FrameCodec.ButtonCode.VOLUME_MUTE -> when (gesture) {
                ButtonGesture.SHORT_PRESS -> GestureAction.VOLUME_MUTE
                ButtonGesture.DOUBLE_TAP -> GestureAction.PLAY_PAUSE
                ButtonGesture.LONG_PRESS -> GestureAction.VOLUME_MUTE
            }
            com.cbsync.app.ble.FrameCodec.ButtonCode.MENU,
            com.cbsync.app.ble.FrameCodec.ButtonCode.MODE_SAB,
            com.cbsync.app.ble.FrameCodec.ButtonCode.MODE_HU,
            -> GestureAction.NONE
        }

    fun hasDoubleTapAction(button: com.cbsync.app.ble.FrameCodec.ButtonCode): Boolean =
        actionFor(button, ButtonGesture.DOUBLE_TAP) != GestureAction.NONE
}
