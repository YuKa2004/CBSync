package com.cbsync.app.media

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.service.media.MediaBrowserService

data class MediaAppInfo(
    val packageName: String,
    val label: String,
    val hasMediaBrowser: Boolean,
    val hasMediaButton: Boolean,
    val isLauncher: Boolean,
) {
    val isMediaApp: Boolean get() = hasMediaBrowser || hasMediaButton
}

/**
 * Dynamically discovers installed media apps via MediaBrowserService / ACTION_MEDIA_BUTTON,
 * with an optional "show all installed apps" mode so modded/patched apps (e.g. YouTube Music
 * Morphe) that do not advertise standard media intents are still selectable.
 */
class MediaAppSelector(context: Context) {
    private val pm = context.applicationContext.packageManager
    private val ownPackage = context.packageName

    private data class Flags(
        var mediaBrowser: Boolean = false,
        var mediaButton: Boolean = false,
        var launcher: Boolean = false,
    )

    @Suppress("DEPRECATION")
    fun discoverApps(showAllInstalled: Boolean): List<MediaAppInfo> {
        val flags = mutableMapOf<String, Flags>()

        runCatching {
            val intent = Intent(MediaBrowserService.SERVICE_INTERFACE)
            pm.queryIntentServices(intent, 0).forEach { ri ->
                ri.serviceInfo?.packageName?.let { pkg ->
                    flags.getOrPut(pkg) { Flags() }.mediaBrowser = true
                }
            }
        }
        runCatching {
            val intent = Intent(Intent.ACTION_MEDIA_BUTTON)
            pm.queryBroadcastReceivers(intent, 0).forEach { ri ->
                ri.activityInfo?.packageName?.let { pkg ->
                    flags.getOrPut(pkg) { Flags() }.mediaButton = true
                }
            }
        }
        if (showAllInstalled) {
            runCatching {
                val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                pm.queryIntentActivities(intent, 0).forEach { ri ->
                    ri.activityInfo?.packageName?.let { pkg ->
                        flags.getOrPut(pkg) { Flags() }.launcher = true
                    }
                }
            }
        }

        return flags.entries
            .filter { (pkg, f) -> pkg != ownPackage && (showAllInstalled || f.mediaBrowser || f.mediaButton) }
            .map { (pkg, f) ->
                MediaAppInfo(
                    packageName = pkg,
                    label = labelFor(pkg),
                    hasMediaBrowser = f.mediaBrowser,
                    hasMediaButton = f.mediaButton,
                    isLauncher = f.launcher,
                )
            }
            .sortedWith(
                compareByDescending<MediaAppInfo> { it.isMediaApp }
                    .thenBy { it.label.lowercase() },
            )
    }

    @Suppress("DEPRECATION")
    fun hasMediaButtonReceiver(packageName: String): Boolean = runCatching {
        val intent = Intent(Intent.ACTION_MEDIA_BUTTON).setPackage(packageName)
        pm.queryBroadcastReceivers(intent, 0).isNotEmpty()
    }.getOrDefault(false)

    fun labelFor(packageName: String): String {
        val info: ApplicationInfo? = runCatching { pm.getApplicationInfo(packageName, 0) }.getOrNull()
        return info?.let { runCatching { pm.getApplicationLabel(it).toString() }.getOrNull() } ?: packageName
    }
}
