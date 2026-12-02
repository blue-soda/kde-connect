/*
 * SPDX-FileCopyrightText: 2026 KDE Connect contributors
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

package org.kde.kdeconnect.plugins.hotspot

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.preference.Preference
import org.kde.kdeconnect.ui.PluginSettingsFragment
import org.kde.kdeconnect_tp.R

/**
 * Settings for the phone whose hotspot will be controlled. On Android 16+ the user
 * has to grant the special "modify system settings" permission once; this screen
 * provides a shortcut for that.
 */
class HotspotSettingsFragment : PluginSettingsFragment() {

    private var grantPreference: Preference? = null

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        super.onCreatePreferences(savedInstanceState, rootKey)

        grantPreference = Preference(requireContext()).apply {
            key = KEY_GRANT_PERMISSION
            title = getString(R.string.hotspot_settings_grant_title)
            setOnPreferenceClickListener {
                openWriteSettings()
                true
            }
        }
        grantPreference?.let { preferenceScreen.addPreference(it) }

        preferenceScreen.addPreference(
            Preference(requireContext()).apply {
                key = KEY_OPEN_SETTINGS
                title = getString(R.string.hotspot_settings_open_title)
                summary = getString(R.string.hotspot_settings_open_summary)
                setOnPreferenceClickListener {
                    openHotspotSettings()
                    true
                }
            }
        )

        updateGrantSummary()
    }

    override fun onResume() {
        super.onResume()
        updateGrantSummary()
    }

    private fun updateGrantSummary() {
        grantPreference?.summary = if (Settings.System.canWrite(requireContext())) {
            getString(R.string.hotspot_settings_granted)
        } else {
            getString(R.string.hotspot_settings_grant_summary)
        }
    }

    private fun openWriteSettings() {
        val packageUri = Uri.parse("package:${requireContext().packageName}")
        val intents = listOf(
            Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS).setData(packageUri),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).setData(packageUri),
        )
        for (intent in intents) {
            try {
                startActivity(intent)
                return
            } catch (_: Exception) {
                // Try the next, more generic screen.
            }
        }
        Toast.makeText(requireContext(), R.string.hotspot_settings_unavailable, Toast.LENGTH_SHORT)
            .show()
    }

    private fun openHotspotSettings() {
        val intents = listOf(
            Intent(ACTION_TETHER_SETTINGS),
            Intent(Settings.ACTION_WIRELESS_SETTINGS),
            Intent(Settings.ACTION_SETTINGS),
        )
        for (intent in intents) {
            try {
                startActivity(intent)
                return
            } catch (_: Exception) {
                // Try the next, more generic screen.
            }
        }
        Toast.makeText(requireContext(), R.string.hotspot_settings_unavailable, Toast.LENGTH_SHORT)
            .show()
    }

    companion object {
        private const val KEY_GRANT_PERMISSION = "hotspot_grant_permission"
        private const val KEY_OPEN_SETTINGS = "hotspot_open_settings"

        // Settings.ACTION_TETHER_SETTINGS is a system API and is not exposed in the
        // public SDK, so use its stable action string here.
        private const val ACTION_TETHER_SETTINGS = "android.settings.TETHER_SETTINGS"

        fun newInstance(pluginKey: String, deviceId: String): HotspotSettingsFragment {
            return HotspotSettingsFragment().apply {
                setArguments(pluginKey, deviceId)
            }
        }
    }
}
