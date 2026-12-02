/*
 * SPDX-FileCopyrightText: 2026 KDE Connect contributors
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

package org.kde.kdeconnect.plugins.recent

import android.os.Bundle
import android.text.format.DateUtils
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.kde.kdeconnect.KdeConnect
import org.kde.kdeconnect.ui.compose.KdeTheme
import org.kde.kdeconnect.ui.compose.KdeTopAppBar
import org.kde.kdeconnect.ui.compose.components.DeviceDisconnectedOverlay
import org.kde.kdeconnect_tp.R

class RecentInfoActivity : AppCompatActivity() {

    private lateinit var plugin: RecentInfoPlugin

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val deviceId = intent.getStringExtra(EXTRA_DEVICE_ID) ?: return finish()
        plugin = KdeConnect.getInstance().getDevicePlugin<RecentInfoPlugin>(deviceId)
            ?: return finish()

        setContent { RecentInfoScreen() }
    }

    override fun onResume() {
        super.onResume()
        if (::plugin.isInitialized) {
            plugin.refreshWindowMinutes()
            plugin.requestRecent()
        }
    }

    override fun onDestroy() {
        if (::plugin.isInitialized && isFinishing) {
            plugin.clear()
        }
        super.onDestroy()
    }

    @Composable
    private fun RecentInfoScreen() {
        val state by plugin.state.collectAsStateWithLifecycle()
        val tabs = buildList {
            if (plugin.supportsNotifications) add(RecentTab.NOTIFICATIONS)
            if (plugin.supportsSms) add(RecentTab.SMS)
        }
        var selectedTab by rememberSaveable { mutableIntStateOf(0) }
        val selectedIndex = selectedTab.coerceIn(0, (tabs.size - 1).coerceAtLeast(0))
        val windowMinutes by plugin.windowMinutes.collectAsStateWithLifecycle()

        KdeTheme(this) {
            Scaffold(
                modifier = Modifier.safeDrawingPadding(),
                topBar = {
                    KdeTopAppBar(
                        title = stringResource(R.string.recent_title),
                        subTitle = plugin.device.name,
                        navIconOnClick = { onBackPressedDispatcher.onBackPressed() },
                        navIconDescription = getString(
                            androidx.appcompat.R.string.abc_action_bar_up_description
                        ),
                        actions = {
                            IconButton(onClick = { plugin.requestRecent() }) {
                                Icon(
                                    Icons.Default.Refresh,
                                    contentDescription = stringResource(R.string.recent_refresh),
                                )
                            }
                        },
                    )
                },
            ) { scaffoldPadding ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(scaffoldPadding)
                ) {
                    Column(modifier = Modifier.fillMaxSize()) {
                        if (tabs.size > 1) {
                            TabRow(selectedTabIndex = selectedIndex) {
                                tabs.forEachIndexed { index, tab ->
                                    Tab(
                                        selected = index == selectedIndex,
                                        onClick = { selectedTab = index },
                                        text = { Text(tabTitle(tab)) },
                                    )
                                }
                            }
                        } else if (tabs.size == 1) {
                            Text(
                                text = tabTitle(tabs.first()),
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                            )
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(R.string.recent_window_label),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            listOf(1, 5, 15).forEach { minutes ->
                                FilterChip(
                                    selected = windowMinutes == minutes,
                                    onClick = {
                                        plugin.setWindowMinutes(minutes)
                                        plugin.requestRecent()
                                    },
                                    label = {
                                        Text(
                                            stringResource(
                                                R.string.recent_window_option,
                                                minutes,
                                            )
                                        )
                                    },
                                )
                            }
                        }

                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                        ) {
                            when {
                                state.error != null -> {
                                    EmptyMessage(errorText(state.error!!))
                                }

                                state.loading -> {
                                    Box(
                                        modifier = Modifier.fillMaxSize(),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        CircularProgressIndicator()
                                    }
                                }

                                tabs.isEmpty() -> {
                                    EmptyMessage(stringResource(R.string.recent_error_unsupported))
                                }

                                tabs[selectedIndex] == RecentTab.NOTIFICATIONS -> {
                                    NotificationList(state.notifications, windowMinutes)
                                }

                                else -> {
                                    SmsList(state.sms, windowMinutes)
                                }
                            }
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
    private fun tabTitle(tab: RecentTab): String {
        return when (tab) {
            RecentTab.NOTIFICATIONS -> stringResource(R.string.recent_tab_notifications)
            RecentTab.SMS -> stringResource(R.string.recent_tab_sms)
        }
    }

    @Composable
    private fun errorText(error: RecentInfoError): String {
        return when (error) {
            RecentInfoError.UNSUPPORTED -> stringResource(R.string.recent_error_unsupported)
            RecentInfoError.INVALID_RESPONSE -> stringResource(R.string.recent_error_invalid)
        }
    }

    @Composable
    private fun NotificationList(items: List<RecentNotificationItem>, windowMinutes: Int) {
        if (items.isEmpty()) {
            EmptyMessage(stringResource(R.string.recent_empty_notifications, windowMinutes))
            return
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(items) { item ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = item.appName.ifBlank {
                                    stringResource(R.string.recent_unknown_app)
                                },
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = relativeTime(item.time),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }

                        val title = item.title?.takeIf { it.isNotBlank() }
                        val body = item.text?.takeIf { it.isNotBlank() }
                            ?: item.ticker?.takeIf { it.isNotBlank() }

                        Text(
                            text = title ?: stringResource(R.string.recent_notification_untitled),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (body != null) {
                            Text(
                                text = body,
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 4,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun SmsList(items: List<RecentSmsItem>, windowMinutes: Int) {
        if (items.isEmpty()) {
            EmptyMessage(stringResource(R.string.recent_empty_sms, windowMinutes))
            return
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(items) { item ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = item.addresses.joinToString(", ").ifBlank {
                                    stringResource(R.string.recent_sms_unknown_sender)
                                },
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = relativeTime(item.date),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text(
                            text = item.body.ifBlank {
                                stringResource(R.string.recent_sms_no_text)
                            },
                            style = MaterialTheme.typography.bodyLarge,
                            maxLines = 5,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = stringResource(
                                if (item.isIncoming) {
                                    R.string.recent_sms_incoming
                                } else {
                                    R.string.recent_sms_outgoing
                                }
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }

    @Composable
    private fun EmptyMessage(text: String) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(32.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
            )
        }
    }

    private fun relativeTime(time: Long): String {
        if (time <= 0L) return ""
        return DateUtils.getRelativeTimeSpanString(
            time,
            System.currentTimeMillis(),
            DateUtils.MINUTE_IN_MILLIS,
        ).toString()
    }

    private enum class RecentTab {
        NOTIFICATIONS,
        SMS,
    }

    companion object {
        const val EXTRA_DEVICE_ID = "deviceId"
    }
}
