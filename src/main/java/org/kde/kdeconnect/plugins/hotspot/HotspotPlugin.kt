/*
 * SPDX-FileCopyrightText: 2026 KDE Connect contributors
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

package org.kde.kdeconnect.plugins.hotspot

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.kde.kdeconnect.DeviceType
import org.kde.kdeconnect.NetworkPacket
import org.kde.kdeconnect.helpers.IntentHelper
import org.kde.kdeconnect.helpers.ThreadHelper
import org.kde.kdeconnect.plugins.Plugin
import org.kde.kdeconnect.plugins.PluginFactory.LoadablePlugin
import org.kde.kdeconnect.ui.PluginSettingsFragment
import org.kde.kdeconnect_tp.R

/**
 * Lets a paired phone toggle the Wi-Fi hotspot of the other phone.
 *
 * The request is intentionally a separate plugin instead of a generic "run command":
 * this way it can be enabled/disabled per device from the plugin settings and the
 * receiving side can validate the request without giving arbitrary command execution.
 */
@LoadablePlugin
class HotspotPlugin : Plugin() {

    private val _remoteStatus = MutableStateFlow(HotspotStatus())
    val remoteStatus: StateFlow<HotspotStatus> = _remoteStatus.asStateFlow()

    private var controller: HotspotController? = null
    private val commandLock = Any()
    private var commandInFlight = false
    private var pendingCommand: Boolean? = null

    override val displayName: String
        get() = context.getString(R.string.pref_plugin_hotspot)

    override val description: String
        get() = context.getString(R.string.pref_plugin_hotspot_desc)

    override val isEnabledByDefault: Boolean = true

    override val hasSettings: Boolean = true

    override val settingsScope = SettingsScope.PER_PLUGIN

    override fun getSettingsFragment(activity: Activity): PluginSettingsFragment {
        return HotspotSettingsFragment.newInstance(pluginKey, device.deviceId)
    }

    override fun onCreate() {
        val newController = try {
            HotspotControllerFactory.create(context)
        } catch (e: Throwable) {
            // Android may throw while loading the API 36 implementation on an older
            // device. The plugin still works as a "open remote settings" action.
            Log.w(TAG, "Could not create hotspot controller", e)
            null
        }
        controller = newController
        try {
            newController?.start { enabled ->
                sendStatus(HotspotResult(enabled = enabled))
            }
        } catch (e: Throwable) {
            // Never let a tethering-callback registration failure remove the whole
            // plugin: doing so would make the hotspot button disappear entirely.
            Log.w(TAG, "Could not start hotspot controller", e)
            controller = null
        }
    }

    override fun onDestroy() {
        try {
            controller?.stop()
        } catch (e: Throwable) {
            Log.w(TAG, "Could not stop hotspot controller", e)
        }
        controller = null
        _remoteStatus.value = HotspotStatus()
    }

    override fun getUiButtons(): List<PluginUiButton> {
        // The button is only useful when the other side is a phone. Tablets and TVs
        // can also run this app, but the feature is about controlling a phone.
        if (device.deviceType != DeviceType.PHONE) {
            return emptyList()
        }

        return listOf(
            PluginUiButton(
                context.getString(R.string.hotspot_button),
                R.drawable.ic_hotspot_24dp,
            ) { parentActivity ->
                val intent = Intent(parentActivity, HotspotActivity::class.java)
                intent.putExtra(HotspotActivity.EXTRA_DEVICE_ID, device.deviceId)
                parentActivity.startActivity(intent)
            },
        )
    }

    override fun onPacketReceived(np: NetworkPacket): Boolean {
        return when (np.type) {
            PACKET_TYPE_HOTSPOT_REQUEST -> {
                handleRequest(np)
                true
            }

            PACKET_TYPE_HOTSPOT -> {
                handleStatus(np)
                true
            }

            else -> false
        }
    }

    private fun handleRequest(np: NetworkPacket) {
        when (np.getString(KEY_ACTION)) {
            ACTION_SET -> {
                enqueueSetEnabled(np.getBoolean(KEY_ENABLE, false))
            }

            ACTION_GET -> {
                val currentController = controller
                sendStatus(
                    HotspotResult(
                        enabled = currentController?.currentEnabled(),
                        error = if (currentController?.available == false) {
                            HotspotError.UNSUPPORTED
                        } else {
                            null
                        },
                    ),
                )
            }

            ACTION_OPEN_SETTINGS -> controller?.openHotspotSettings()
        }
    }

    /**
     * Serialize hotspot commands and coalesce rapid requests to the latest desired
     * state. Retries and double taps therefore cannot overlap, and ON followed by
     * OFF always ends in OFF.
     */
    private fun enqueueSetEnabled(enable: Boolean) {
        val shouldStart = synchronized(commandLock) {
            pendingCommand = enable
            if (commandInFlight) {
                false
            } else {
                commandInFlight = true
                true
            }
        }
        if (shouldStart) {
            processNextCommand()
        }
    }

    private fun processNextCommand() {
        val enable = synchronized(commandLock) {
            val next = pendingCommand
            if (next == null) {
                commandInFlight = false
                null
            } else {
                pendingCommand = null
                next
            }
        } ?: return

        executeSetEnabled(enable) { result ->
            try {
                sendStatus(result)
            } finally {
                val hasNext = synchronized(commandLock) {
                    if (pendingCommand == null) {
                        commandInFlight = false
                        false
                    } else {
                        true
                    }
                }
                if (hasNext) {
                    processNextCommand()
                }
            }
        }
    }

    private fun executeSetEnabled(enable: Boolean, done: (HotspotResult) -> Unit) {
        val currentController = controller
        if (currentController == null) {
            done(HotspotResult(error = HotspotError.UNSUPPORTED))
            return
        }

        currentController.setEnabled(enable) { result ->
            when (result.error) {
                HotspotError.PERMISSION, HotspotError.RESTRICTED -> {
                    // Try the public API from a root process first. It both
                    // bypasses OEM restrictions and works without the app
                    // itself holding WRITE_SETTINGS.
                    ThreadHelper.runOnNewThread {
                        if (RootTetherBridge.setEnabled(context, enable)) {
                            done(HotspotResult(enabled = enable))
                        } else {
                            if (result.error == HotspotError.PERMISSION) {
                                // The permission has to be granted on this
                                // phone, so ask locally instead of making the
                                // other device open settings.
                                notifyPermissionNeeded()
                            }
                            done(result)
                        }
                    }
                }

                else -> done(result)
            }
        }
    }

    private fun handleStatus(np: NetworkPacket) {
        val previous = _remoteStatus.value
        val enabled = if (np.has(KEY_ENABLED)) {
            np.getBoolean(KEY_ENABLED)
        } else {
            previous.enabled
        }
        val available = if (np.has(KEY_AVAILABLE)) {
            np.getBoolean(KEY_AVAILABLE)
        } else {
            previous.available
        }
        val error = HotspotError.fromKey(np.getStringOrNull(KEY_ERROR))

        _remoteStatus.value = HotspotStatus(
            enabled = enabled,
            available = available,
            loading = false,
            error = error,
            pendingEnabled = null,
        )
    }

    private fun sendStatus(result: HotspotResult) {
        val np = NetworkPacket(PACKET_TYPE_HOTSPOT)
        val enabled = result.enabled ?: controller?.currentEnabled()
        enabled?.let { np[KEY_ENABLED] = it }
        np[KEY_AVAILABLE] = controller?.available ?: false
        result.error?.let { np[KEY_ERROR] = it.key }
        device.sendPacket(np)
    }

    private fun notifyPermissionNeeded() {
        val intent = Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS).apply {
            data = Uri.parse("package:${context.packageName}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        IntentHelper.startActivityFromBackgroundOrCreateNotification(
            context,
            intent,
            context.getString(R.string.hotspot_permission_notification_title),
        )
    }

    fun requestState() {
        _remoteStatus.value = _remoteStatus.value.copy(
            loading = true,
            error = null,
            pendingEnabled = null,
        )
        sendRequest(ACTION_GET)
    }

    fun requestSetEnabled(enable: Boolean) {
        _remoteStatus.value = _remoteStatus.value.copy(
            loading = true,
            error = null,
            pendingEnabled = enable,
        )
        sendRequest(ACTION_SET) { np ->
            np[KEY_ENABLE] = enable
        }
    }

    fun requestOpenSettings() {
        sendRequest(ACTION_OPEN_SETTINGS)
    }

    private fun sendRequest(action: String, configure: (NetworkPacket) -> Unit = {}) {
        val np = NetworkPacket(PACKET_TYPE_HOTSPOT_REQUEST)
        np[KEY_ACTION] = action
        configure(np)
        device.sendPacket(np)
    }

    // This plugin is symmetric: every device both sends and receives hotspot
    // requests, status packets, and control requests. Both directions must be
    // advertised or capability matching will exclude the plugin on the peer.
    override val supportedPacketTypes: Array<String> = arrayOf(
        PACKET_TYPE_HOTSPOT_REQUEST,
        PACKET_TYPE_HOTSPOT,
    )

    override val outgoingPacketTypes: Array<String> = arrayOf(
        PACKET_TYPE_HOTSPOT_REQUEST,
        PACKET_TYPE_HOTSPOT,
    )

    companion object {
        private const val TAG = "HotspotPlugin"

        const val PACKET_TYPE_HOTSPOT_REQUEST = "kdeconnect.hotspot.request"
        const val PACKET_TYPE_HOTSPOT = "kdeconnect.hotspot"

        private const val KEY_ACTION = "action"
        private const val KEY_ENABLE = "enable"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_AVAILABLE = "available"
        private const val KEY_ERROR = "error"

        private const val ACTION_SET = "set"
        private const val ACTION_GET = "get"
        private const val ACTION_OPEN_SETTINGS = "openSettings"
    }
}
