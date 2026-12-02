/*
 * SPDX-FileCopyrightText: 2026 KDE Connect contributors
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

package org.kde.kdeconnect.plugins.recent

import android.app.Activity
import android.content.Intent
import android.provider.Telephony
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.kde.kdeconnect.DeviceType
import org.kde.kdeconnect.NetworkPacket
import org.kde.kdeconnect.plugins.Plugin
import org.kde.kdeconnect.plugins.PluginFactory.LoadablePlugin
import org.kde.kdeconnect.ui.PluginSettingsFragment
import org.kde.kdeconnect_tp.R
import java.util.UUID

data class RecentNotificationItem(
    val id: String,
    val appName: String,
    val title: String?,
    val text: String?,
    val ticker: String?,
    val time: Long,
)

data class RecentSmsItem(
    val addresses: List<String>,
    val body: String,
    val date: Long,
    val type: Int,
    val read: Boolean,
) {
    val isIncoming: Boolean
        get() = type == Telephony.Sms.MESSAGE_TYPE_INBOX
}

enum class RecentInfoError {
    UNSUPPORTED,
    INVALID_RESPONSE,
}

data class RecentInfoState(
    val notifications: List<RecentNotificationItem> = emptyList(),
    val sms: List<RecentSmsItem> = emptyList(),
    val loading: Boolean = false,
    val lastUpdated: Long? = null,
    val error: RecentInfoError? = null,
)

/**
 * Pulls a snapshot of the other phone's recent notifications and SMS.
 *
 * The data is only kept in memory on this device. Every [requestRecent] clears
 * the previous result first, so opening the screen repeatedly never accumulates
 * old items.
 */
@LoadablePlugin
class RecentInfoPlugin : Plugin() {

    private val _state = MutableStateFlow(RecentInfoState())
    val state: StateFlow<RecentInfoState> = _state.asStateFlow()

    private val _windowMinutes = MutableStateFlow(DEFAULT_WINDOW_MINUTES)
    val windowMinutes: StateFlow<Int> = _windowMinutes.asStateFlow()

    private var currentRequestId: String? = null

    override val displayName: String
        get() = context.getString(R.string.pref_plugin_recent_info)

    override val description: String
        get() = context.getString(R.string.pref_plugin_recent_info_desc)

    override val isEnabledByDefault: Boolean = true

    override val hasSettings: Boolean = true

    override val settingsScope = SettingsScope.PER_DEVICE

    override fun getSettingsFragment(activity: Activity): PluginSettingsFragment {
        return PluginSettingsFragment.newInstance(
            pluginKey,
            device.deviceId,
            R.xml.recentinfo_preferences,
        )
    }

    override fun onCreate() {
        _windowMinutes.value = currentWindowMinutes()
    }

    val supportsNotifications: Boolean
        get() = device.supportsPacketType(PACKET_TYPE_RECENT_NOTIFICATIONS_REQUEST) &&
            device.canSendPacketType(PACKET_TYPE_RECENT_NOTIFICATIONS)

    val supportsSms: Boolean
        get() = device.supportsPacketType(PACKET_TYPE_RECENT_SMS_REQUEST) &&
            device.canSendPacketType(PACKET_TYPE_RECENT_SMS)

    override fun getUiButtons(): List<PluginUiButton> {
        if (device.deviceType != DeviceType.PHONE) {
            return emptyList()
        }
        if (!supportsNotifications && !supportsSms) {
            return emptyList()
        }

        return listOf(
            PluginUiButton(
                context.getString(R.string.recent_button),
                R.drawable.ic_recent_24dp,
            ) { parentActivity ->
                val intent = Intent(parentActivity, RecentInfoActivity::class.java)
                intent.putExtra(RecentInfoActivity.EXTRA_DEVICE_ID, device.deviceId)
                parentActivity.startActivity(intent)
            },
        )
    }

    fun currentWindowMinutes(): Int {
        val default = DEFAULT_WINDOW_MINUTES.toString()
        val raw = preferences.getString(context.getString(R.string.recent_pref_window_key), default)
        return raw?.toIntOrNull()?.coerceIn(1, 15) ?: DEFAULT_WINDOW_MINUTES
    }

    fun setWindowMinutes(minutes: Int) {
        val clamped = minutes.coerceIn(1, 15)
        preferences.edit {
            putString(context.getString(R.string.recent_pref_window_key), clamped.toString())
        }
        _windowMinutes.value = clamped
    }

    fun refreshWindowMinutes() {
        _windowMinutes.value = currentWindowMinutes()
    }

    fun requestRecent() {
        val requestId = UUID.randomUUID().toString()
        currentRequestId = requestId
        _state.value = RecentInfoState(loading = true)

        val windowMs = currentWindowMinutes() * 60_000L
        var sentAnyRequest = false

        if (supportsNotifications) {
            sendRequest(PACKET_TYPE_RECENT_NOTIFICATIONS_REQUEST, requestId, windowMs)
            sentAnyRequest = true
        }
        if (supportsSms) {
            sendRequest(PACKET_TYPE_RECENT_SMS_REQUEST, requestId, windowMs)
            sentAnyRequest = true
        }

        if (!sentAnyRequest) {
            _state.value = RecentInfoState(error = RecentInfoError.UNSUPPORTED)
        }
    }

    fun clear() {
        currentRequestId = null
        _state.value = RecentInfoState()
    }

    override fun onDestroy() {
        clear()
    }

    private fun sendRequest(type: String, requestId: String, windowMs: Long) {
        val np = NetworkPacket(type)
        np["requestId"] = requestId
        np["windowMs"] = windowMs
        device.sendPacket(np)
    }

    override fun onPacketReceived(np: NetworkPacket): Boolean {
        return when (np.type) {
            PACKET_TYPE_RECENT_NOTIFICATIONS -> {
                if (isCurrentRequest(np)) {
                    val items = parseNotifications(np)
                    _state.value = _state.value.copy(
                        notifications = items,
                        loading = false,
                        lastUpdated = System.currentTimeMillis(),
                        error = null,
                    )
                }
                true
            }

            PACKET_TYPE_RECENT_SMS -> {
                if (isCurrentRequest(np)) {
                    val items = parseSms(np)
                    _state.value = _state.value.copy(
                        sms = items,
                        loading = false,
                        lastUpdated = System.currentTimeMillis(),
                        error = null,
                    )
                }
                true
            }

            else -> false
        }
    }

    private fun isCurrentRequest(np: NetworkPacket): Boolean {
        val requestId = np.getStringOrNull("requestId")
        return requestId == null || requestId == currentRequestId
    }

    private fun parseNotifications(np: NetworkPacket): List<RecentNotificationItem> {
        val array = np.getJsonArray("notifications") ?: return emptyList()
        return array.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            RecentNotificationItem(
                id = obj.string("id") ?: "",
                appName = obj.string("appName") ?: "",
                title = obj.string("title"),
                text = obj.string("text"),
                ticker = obj.string("ticker"),
                time = obj.long("time") ?: 0L,
            )
        }.sortedByDescending { it.time }
    }

    private fun parseSms(np: NetworkPacket): List<RecentSmsItem> {
        val array = np.getJsonArray("messages") ?: return emptyList()
        return array.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val addresses = (obj["addresses"] as? JsonArray)?.mapNotNull { address ->
                ((address as? JsonObject)?.get("address") as? JsonPrimitive)?.content
            } ?: emptyList()
            RecentSmsItem(
                addresses = addresses,
                body = obj.string("body") ?: "",
                date = obj.long("date") ?: 0L,
                type = obj.int("type") ?: 0,
                read = (obj.int("read") ?: 0) != 0,
            )
        }.sortedByDescending { it.date }
    }

    private fun JsonObject.string(key: String): String? {
        return (this[key] as? JsonPrimitive)?.content?.takeUnless { it == "null" }
    }

    private fun JsonObject.long(key: String): Long? {
        return (this[key] as? JsonPrimitive)?.content?.toLongOrNull()
    }

    private fun JsonObject.int(key: String): Int? {
        return (this[key] as? JsonPrimitive)?.content?.toIntOrNull()
    }

    override val supportedPacketTypes: Array<String> = arrayOf(
        PACKET_TYPE_RECENT_NOTIFICATIONS,
        PACKET_TYPE_RECENT_SMS,
    )

    override val outgoingPacketTypes: Array<String> = arrayOf(
        PACKET_TYPE_RECENT_NOTIFICATIONS_REQUEST,
        PACKET_TYPE_RECENT_SMS_REQUEST,
    )

    companion object {
        const val PACKET_TYPE_RECENT_NOTIFICATIONS_REQUEST = "kdeconnect.recent.notifications.request"
        const val PACKET_TYPE_RECENT_NOTIFICATIONS = "kdeconnect.recent.notifications"
        const val PACKET_TYPE_RECENT_SMS_REQUEST = "kdeconnect.recent.sms.request"
        const val PACKET_TYPE_RECENT_SMS = "kdeconnect.recent.sms"

        private const val DEFAULT_WINDOW_MINUTES = 5
    }
}
