/*
 * SPDX-FileCopyrightText: 2026 KDE Connect contributors
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

package org.kde.kdeconnect.plugins.hotspot

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.kde.kdeconnect.KdeConnect
import org.kde.kdeconnect.ui.compose.KdeTheme
import org.kde.kdeconnect.ui.compose.KdeTopAppBar
import org.kde.kdeconnect.ui.compose.components.DeviceDisconnectedOverlay
import org.kde.kdeconnect_tp.R

class HotspotActivity : AppCompatActivity() {

    private lateinit var plugin: HotspotPlugin

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val deviceId = intent.getStringExtra(EXTRA_DEVICE_ID) ?: return finish()
        plugin = KdeConnect.getInstance().getDevicePlugin<HotspotPlugin>(deviceId)
            ?: return finish()

        setContent { HotspotScreen() }
    }

    override fun onResume() {
        super.onResume()
        if (::plugin.isInitialized) {
            plugin.requestState()
        }
    }

    @Composable
    private fun HotspotScreen() {
        val status by plugin.remoteStatus.collectAsStateWithLifecycle()

        KdeTheme(this) {
            Scaffold(
                modifier = Modifier.safeDrawingPadding(),
                topBar = {
                    KdeTopAppBar(
                        title = stringResource(R.string.hotspot_title),
                        subTitle = plugin.device.name,
                        navIconOnClick = { onBackPressedDispatcher.onBackPressed() },
                        navIconDescription = getString(
                            androidx.appcompat.R.string.abc_action_bar_up_description
                        ),
                    )
                },
            ) { scaffoldPadding ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(scaffoldPadding)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        verticalArrangement = Arrangement.spacedBy(24.dp),
                    ) {
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(20.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(16.dp),
                            ) {
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text(
                                        text = stringResource(R.string.hotspot_switch),
                                        style = MaterialTheme.typography.titleLarge,
                                    )
                                    Text(
                                        text = statusText(status),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = if (status.error != null) {
                                            MaterialTheme.colorScheme.error
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                    )
                                }
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    if (status.loading) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(24.dp),
                                            strokeWidth = 2.dp,
                                        )
                                    }
                                    Switch(
                                        checked = status.pendingEnabled
                                            ?: (status.enabled == true),
                                        onCheckedChange = { plugin.requestSetEnabled(it) },
                                        enabled = !status.loading &&
                                            status.available != false &&
                                            status.error != HotspotError.UNSUPPORTED,
                                    )
                                }
                            }
                        }

                        Text(
                            text = stringResource(R.string.hotspot_explanation),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )

                        status.error?.let { error ->
                            Text(
                                text = errorText(error),
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.error,
                            )
                            if (error == HotspotError.PERMISSION) {
                                Button(
                                    onClick = { plugin.requestOpenWriteSettings() },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(stringResource(R.string.hotspot_grant_permission))
                                }
                            }
                        }

                        Button(
                            onClick = { plugin.requestOpenSettings() },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(stringResource(R.string.hotspot_open_settings))
                        }
                    }

                    DeviceDisconnectedOverlay(
                        device = plugin.device,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
    }

    @Composable
    private fun statusText(status: HotspotStatus): String {
        return when {
            status.loading -> stringResource(R.string.hotspot_status_loading)
            status.enabled == true -> stringResource(R.string.hotspot_status_on)
            status.enabled == false -> stringResource(R.string.hotspot_status_off)
            else -> stringResource(R.string.hotspot_status_unknown)
        }
    }

    @Composable
    private fun errorText(error: HotspotError): String {
        return when (error) {
            HotspotError.PERMISSION -> stringResource(R.string.hotspot_error_permission)
            HotspotError.UNSUPPORTED -> stringResource(R.string.hotspot_error_unsupported)
            HotspotError.PROVISIONING -> stringResource(R.string.hotspot_error_provisioning)
            HotspotError.FAILED -> stringResource(R.string.hotspot_error_failed)
        }
    }

    companion object {
        const val EXTRA_DEVICE_ID = "deviceId"
    }
}
