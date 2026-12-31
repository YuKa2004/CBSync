package com.cbsync.app.notifications

import android.app.Notification
import android.service.notification.StatusBarNotification
import java.util.Locale
import kotlin.math.roundToInt

/** Normalized navigation maneuver categories for cluster display / TTS. */
enum class NavManeuver(val label: String) {
    STRAIGHT("Straight / continue"),
    TURN_LEFT("Turn left"),
    TURN_RIGHT("Turn right"),
    SLIGHT_LEFT("Slight left"),
    SLIGHT_RIGHT("Slight right"),
    SHARP_LEFT("Sharp left"),
    SHARP_RIGHT("Sharp right"),
    KEEP_LEFT("Keep left"),
    KEEP_RIGHT("Keep right"),
    U_TURN("U-turn"),
    ROUNDABOUT("Roundabout"),
    MERGE("Merge"),
    EXIT("Exit"),
    DEPART("Depart / head out"),
    ARRIVE("Arrive at destination"),
    UNKNOWN("Unknown maneuver"),
}

data class NavEvent(
    val packageName: String,
    val maneuver: NavManeuver,
    val maneuverText: String,
    val roadName: String?,
    val distanceMeters: Int?,
    val distanceText: String?,
    val rawTitle: String?,
    val rawText: String?,
    val spokenText: String,
    val timestamp: Long,
) {
    val signature: String
        get() = "$maneuver|$maneuverText|${roadName.orEmpty()}|${distanceText.orEmpty()}"
}

/**
 * Local-only parser for Google Maps navigation notifications. Extracts turn-by-turn
 * maneuver, road name and distance from notification title/text/extras; no network access.
 */
object MapsNavParser {
    const val GOOGLE_MAPS_PACKAGE = "com.google.android.apps.maps"

    private val DISTANCE_REGEX = Regex(
        """(\d+(?:[.,]\d+)?)\s*(kilomet(?:er|re)s?|km|met(?:er|re)s?|m|miles?|mi|feet|ft|yards?|yd)\b""",
        RegexOption.IGNORE_CASE,
    )

    private val ROAD_REGEXES = listOf(
        Regex(
            """\b(?:onto|towards?|on)\s+(.+?)(?=\s*(?:[,;]|\s+in\s+\d|\s+\d+(?:[.,]\d+)?\s*(?:km|m|mi|ft|yd)\b)|$)""",
            RegexOption.IGNORE_CASE,
        ),
        Regex(
            """\b(?:via|for)\s+([^,;]+?)(?=\s*(?:[,;]|\s+in\s+\d|\s+\d+(?:[.,]\d+)?\s*(?:km|m|mi|ft|yd)\b)|$)""",
            RegexOption.IGNORE_CASE,
        ),
    )

    private val ROAD_CLAUSE_REGEX = Regex(
        """\s+(?:onto|towards?|on|via)\s+.*$""",
        RegexOption.IGNORE_CASE,
    )

    private val DISTANCE_PHRASE_REGEX = Regex(
        """\s*(?:in\s*)?\d+(?:[.,]\d+)?\s*(?:kilomet(?:er|re)s?|km|met(?:er|re)s?|m|miles?|mi|feet|ft|yards?|yd)\b""",
        RegexOption.IGNORE_CASE,
    )

    private val NAVIGATION_HINT_REGEX = Regex(
        """\b(turn|left|right|straight|continue|head|arrive|destination|roundabout|exit|merge|keep|u-?turn|onto|north|south|east|west|depart)\b""",
        RegexOption.IGNORE_CASE,
    )

    fun parse(sbn: StatusBarNotification): NavEvent? {
        if (sbn.packageName != GOOGLE_MAPS_PACKAGE) return null
        val notification = sbn.notification ?: return null
        val extras = notification.extras ?: return null

        val title = extras.getCharSequence(Notification.EXTRA_TITLE)
            ?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)
            ?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)
            ?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        val summaryText = extras.getCharSequence(Notification.EXTRA_SUMMARY_TEXT)
            ?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        val infoText = extras.getCharSequence(Notification.EXTRA_INFO_TEXT)
            ?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        val textLines = runCatching {
            extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
                ?.mapNotNull { it?.toString()?.trim()?.takeIf { line -> line.isNotEmpty() } }
                .orEmpty()
        }.getOrDefault(emptyList())

        val parts = listOfNotNull(title, text, bigText, subText, summaryText, infoText)
            .plus(textLines)
            .distinct()
            .filter { it.isNotEmpty() }
        if (parts.isEmpty()) return null

        val combined = parts.joinToString(" • ")
        val headingSource = title ?: text ?: bigText ?: combined
        val isNavigationCategory = notification.category == Notification.CATEGORY_NAVIGATION
        val looksLikeNavigation = NAVIGATION_HINT_REGEX.containsMatchIn(combined) ||
            DISTANCE_REGEX.containsMatchIn(combined)
        if (!isNavigationCategory && !looksLikeNavigation) return null

        val distanceMatch = DISTANCE_REGEX.find(headingSource)
            ?: DISTANCE_REGEX.find(text.orEmpty())
            ?: DISTANCE_REGEX.find(combined)
        val distanceText = distanceMatch?.value?.trim()?.takeIf { it.isNotEmpty() }
        val distanceMeters = distanceMatch?.let { match ->
            val value = match.groupValues[1].replace(',', '.').toDoubleOrNull()
            val unit = match.groupValues[2].lowercase(Locale.ROOT)
            if (value == null) null else {
                val factor = when {
                    unit.startsWith("km") || unit.startsWith("kilomet") -> 1000.0
                    unit.startsWith("mi") -> 1609.344
                    unit.startsWith("ft") || unit.startsWith("feet") -> 0.3048
                    unit.startsWith("yd") || unit.startsWith("yard") -> 0.9144
                    else -> 1.0
                }
                (value * factor).roundToInt()
            }
        }

        val roadName = extractRoadName(title)
            ?: extractRoadName(text)
            ?: extractRoadName(bigText)

        var maneuverText = headingSource
            .replace(DISTANCE_PHRASE_REGEX, " ")
            .replace(ROAD_CLAUSE_REGEX, " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
            .trim('•', '-', ',', ';', '.', ' ')
        if (maneuverText.isEmpty()) maneuverText = headingSource.trim()
        val maneuver = detectManeuver("$headingSource $combined")

        if (maneuver == NavManeuver.UNKNOWN &&
            distanceMeters == null &&
            roadName == null &&
            !isNavigationCategory
        ) {
            return null
        }

        val spoken = buildSpokenText(maneuverText, maneuver, roadName, distanceText)
        return NavEvent(
            packageName = sbn.packageName,
            maneuver = maneuver,
            maneuverText = maneuverText,
            roadName = roadName,
            distanceMeters = distanceMeters,
            distanceText = distanceText,
            rawTitle = title,
            rawText = text,
            spokenText = spoken,
            timestamp = sbn.postTime.takeIf { it > 0 } ?: System.currentTimeMillis(),
        )
    }

    private fun extractRoadName(source: String?): String? {
        val value = source?.trim().orEmpty()
        if (value.isEmpty()) return null
        for (regex in ROAD_REGEXES) {
            val match = regex.find(value) ?: continue
            val candidate = match.groupValues.getOrNull(1)
                ?.replace(DISTANCE_PHRASE_REGEX, " ")
                ?.substringBefore('\n')
                ?.trim()
                ?.trim('•', '-', ',', ';', '.', ' ')
                ?.takeIf { it.isNotEmpty() && !it.equals("destination", ignoreCase = true) }
            if (candidate != null) return candidate
        }
        return null
    }

    private fun detectManeuver(text: String): NavManeuver {
        val lower = text.lowercase(Locale.ROOT)
        fun has(vararg words: String): Boolean =
            words.any { Regex("""\b${Regex.escape(it)}\b""").containsMatchIn(lower) }

        return when {
            has("u-turn", "u turn", "uturn") -> NavManeuver.U_TURN
            has("roundabout", "rotary", "traffic circle") -> NavManeuver.ROUNDABOUT
            Regex("""keep\s+left""").containsMatchIn(lower) -> NavManeuver.KEEP_LEFT
            Regex("""keep\s+right""").containsMatchIn(lower) -> NavManeuver.KEEP_RIGHT
            has("sharp") && has("left") -> NavManeuver.SHARP_LEFT
            has("sharp") && has("right") -> NavManeuver.SHARP_RIGHT
            (has("slight") && has("left")) ||
                Regex("""bear\s+left""").containsMatchIn(lower) -> NavManeuver.SLIGHT_LEFT
            (has("slight") && has("right")) ||
                Regex("""bear\s+right""").containsMatchIn(lower) -> NavManeuver.SLIGHT_RIGHT
            has("merge") -> NavManeuver.MERGE
            Regex("""(?:take\s+)?exit\b""").containsMatchIn(lower) -> NavManeuver.EXIT
            has("arrive", "arrived", "destination") -> NavManeuver.ARRIVE
            has("turn") && has("left") -> NavManeuver.TURN_LEFT
            has("turn") && has("right") -> NavManeuver.TURN_RIGHT
            has("left") -> NavManeuver.TURN_LEFT
            has("right") -> NavManeuver.TURN_RIGHT
            has("straight", "continue", "head", "follow") -> NavManeuver.STRAIGHT
            has("depart", "start") -> NavManeuver.DEPART
            else -> NavManeuver.UNKNOWN
        }
    }

    private fun buildSpokenText(
        maneuverText: String,
        maneuver: NavManeuver,
        roadName: String?,
        distanceText: String?,
    ): String {
        val instruction = maneuverText.ifBlank { maneuver.label }
        val withRoad = if (roadName.isNullOrBlank() ||
            instruction.contains(roadName, ignoreCase = true)
        ) {
            instruction
        } else {
            val connector = if (maneuver == NavManeuver.STRAIGHT ||
                maneuver == NavManeuver.DEPART
            ) " on " else " onto "
            "$instruction$connector$roadName"
        }
        return if (distanceText.isNullOrBlank()) withRoad else "$withRoad in $distanceText"
    }
}
