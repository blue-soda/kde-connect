/*
 * SPDX-FileCopyrightText: 2026 KDE Connect contributors
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

package org.kde.kdeconnect.plugins.hotspot

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import org.kde.kdeconnect.helpers.IntentHelper
import org.kde.kdeconnect_tp.R

/**
 * Errors that can be reported by the device that owns the hotspot.
 *
 * The keys are part of our packet format, so don't rename them without keeping the
 * receiving side backward compatible.
 */
enum class HotspotError(val key: String) {
    PERMISSION("permission"),
    RESTRICTED("restricted"),
    UNSUPPORTED("unsupported"),
    PROVISIONING("provisioning"),
    FAILED("failed");

    companion object {
        fun fromKey(key: String?): HotspotError? = entries.firstOrNull { it.key == key }
    }
}

/**
 * State of the remote device's Wi-Fi hotspot, as shown in [HotspotActivity].
 *
 * A null [enabled] means the remote device could not determine its state. A null
 * [available] means we haven't received a status packet from it yet.
 */
data class HotspotStatus(
    val enabled: Boolean? = null,
    val available: Boolean? = null,
    val loading: Boolean = false,
    val error: HotspotError? = null,
    /** The value the user just selected, shown until the remote confirms it. */
    val pendingEnabled: Boolean? = null,
)

internal data class HotspotResult(
    val enabled: Boolean? = null,
    val error: HotspotError? = null,
)

internal interface HotspotController {
    val available: Boolean

    /** Start listening for external hotspot state changes (manual toggles, etc.). */
    fun start(onStateChanged: (Boolean) -> Unit) {}

    fun stop() {}

    fun currentEnabled(): Boolean?

    fun setEnabled(enable: Boolean, callback: (HotspotResult) -> Unit)

    fun openHotspotSettings()

    fun openWriteSettings()
}

internal object HotspotControllerFactory {
    fun create(context: Context): HotspotController {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
            try {
                return Api36HotspotController(context.applicationContext)
            } catch (e: LinkageError) {
                // Defensive: some OEM builds may not ship the expected class even
                // though the SDK level says they do.
                Log.w("HotspotController", "API 36 hotspot controller unavailable", e)
            } catch (e: Exception) {
                Log.w("HotspotController", "API 36 hotspot controller failed", e)
            }
        }
        return LegacyHotspotController(context.applicationContext)
    }
}

/**
 * Android 10-15 have no public hotspot toggle API. We can still provide a useful
 * fallback: open the system hotspot settings on the remote device and let its user
 * flip the switch manually.
 */
private class LegacyHotspotController(private val context: Context) : HotspotController {
    override val available: Boolean = false

    override fun currentEnabled(): Boolean? = null

    override fun setEnabled(enable: Boolean, callback: (HotspotResult) -> Unit) {
        openHotspotSettings()
        callback(HotspotResult(error = HotspotError.UNSUPPORTED))
    }

    override fun openHotspotSettings() = HotspotIntents.openHotspotSettings(context)

    override fun openWriteSettings() = HotspotIntents.openWriteSettings(context)
}

internal object HotspotIntents {
    private const val TAG = "HotspotIntents"

    // Settings.ACTION_TETHER_SETTINGS is a system API and is not exposed in the
    // public SDK, so use its stable action string here.
    private const val ACTION_TETHER_SETTINGS = "android.settings.TETHER_SETTINGS"

    fun openHotspotSettings(context: Context) {
        openFirstResolved(
            context,
            listOf(
                Intent(ACTION_TETHER_SETTINGS),
                Intent(Settings.ACTION_WIRELESS_SETTINGS),
                Intent(Settings.ACTION_SETTINGS),
            ),
            context.getString(R.string.hotspot_settings_notification_title),
        )
    }

    fun openWriteSettings(context: Context) {
        val packageUri = Uri.parse("package:${context.packageName}")
        openFirstResolved(
            context,
            listOf(
                Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS).setData(packageUri),
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).setData(packageUri),
                Intent(Settings.ACTION_SETTINGS),
            ),
            context.getString(R.string.hotspot_permission_notification_title),
        )
    }

    private fun openFirstResolved(context: Context, intents: List<Intent>, title: String) {
        for (intent in intents) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (intent.resolveActivity(context.packageManager) == null) {
                continue
            }
            try {
                // On Android 10+ starting an activity from the background is restricted,
                // so this helper shows a notification when the app is not in the foreground.
                IntentHelper.startActivityFromBackgroundOrCreateNotification(context, intent, title)
                return
            } catch (_: ActivityNotFoundException) {
                // Try the next, more generic settings screen.
            } catch (e: Exception) {
                Log.w(TAG, "Could not open settings", e)
            }
        }
        Log.w(TAG, "No settings activity could be resolved")
    }
}
