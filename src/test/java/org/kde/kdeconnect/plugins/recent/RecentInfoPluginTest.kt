/*
 * SPDX-FileCopyrightText: 2026 KDE Connect contributors
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

package org.kde.kdeconnect.plugins.recent

import io.mockk.every
import io.mockk.mockk
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.kde.kdeconnect.Device
import org.kde.kdeconnect.DeviceType
import org.kde.kdeconnect.MockContext
import org.kde.kdeconnect.NetworkPacket

class RecentInfoPluginTest {

    private fun createPlugin(
        type: DeviceType = DeviceType.PHONE,
        notifications: Boolean = true,
        sms: Boolean = true,
    ): RecentInfoPlugin {
        val plugin = RecentInfoPlugin()
        val device = mockk<Device> {
            every { deviceType } returns type
            every { deviceId } returns "test-device"
            every { supportsPacketType(RecentInfoPlugin.PACKET_TYPE_RECENT_NOTIFICATIONS_REQUEST) } returns notifications
            every { canSendPacketType(RecentInfoPlugin.PACKET_TYPE_RECENT_NOTIFICATIONS) } returns notifications
            every { supportsPacketType(RecentInfoPlugin.PACKET_TYPE_RECENT_SMS_REQUEST) } returns sms
            every { canSendPacketType(RecentInfoPlugin.PACKET_TYPE_RECENT_SMS) } returns sms
            every { sendPacket(any()) } returns Unit
        }
        val context = MockContext.create {
            every { getString(any()) } returns "STRING"
        }
        plugin.setContext(context, device)
        return plugin
    }

    @Test
    fun buttonIsShownForPhoneWithNotifications() {
        val buttons = createPlugin(notifications = true, sms = false).getUiButtons()
        assertEquals(1, buttons.size)
        assertEquals("STRING", buttons.single().name)
    }

    @Test
    fun buttonIsShownForPhoneWithSmsOnly() {
        val buttons = createPlugin(notifications = false, sms = true).getUiButtons()
        assertEquals(1, buttons.size)
    }

    @Test
    fun buttonIsHiddenWithoutCapabilitiesOrForNonPhone() {
        assertTrue(createPlugin(notifications = false, sms = false).getUiButtons().isEmpty())
        assertTrue(
            createPlugin(type = DeviceType.DESKTOP).getUiButtons().isEmpty()
        )
    }

    @Test
    fun windowPreferenceIsClamped() {
        val plugin = createPlugin()
        // MockContext returns "STRING" for every getString() call, including the pref key.
        val key = "STRING"
        assertEquals(5, plugin.currentWindowMinutes())

        plugin.preferences.edit().putString(key, "1").apply()
        assertEquals(1, plugin.currentWindowMinutes())

        plugin.preferences.edit().putString(key, "15").apply()
        assertEquals(15, plugin.currentWindowMinutes())

        plugin.preferences.edit().putString(key, "99").apply()
        assertEquals(15, plugin.currentWindowMinutes())

        plugin.preferences.edit().putString(key, "0").apply()
        assertEquals(1, plugin.currentWindowMinutes())

        plugin.setWindowMinutes(15)
        assertEquals(15, plugin.currentWindowMinutes())
        assertEquals(15, plugin.windowMinutes.value)
    }

    @Test
    fun responseReplacesPreviousNotifications() {
        val plugin = createPlugin()
        plugin.requestRecent()
        assertTrue(plugin.state.value.loading)

        val first = NetworkPacket(RecentInfoPlugin.PACKET_TYPE_RECENT_NOTIFICATIONS)
        first["notifications"] = buildJsonArray {
            addJsonObject {
                put("id", "1")
                put("appName", "App")
                put("title", "First")
                put("text", "Body")
                put("time", 1234L)
            }
        }
        plugin.onPacketReceived(first)
        assertEquals(1, plugin.state.value.notifications.size)
        assertEquals("First", plugin.state.value.notifications.single().title)

        // A new request starts with an empty result, and the next response replaces it.
        plugin.requestRecent()
        assertTrue(plugin.state.value.notifications.isEmpty())
        assertTrue(plugin.state.value.loading)

        val second = NetworkPacket(RecentInfoPlugin.PACKET_TYPE_RECENT_NOTIFICATIONS)
        second["notifications"] = buildJsonArray {
            addJsonObject {
                put("id", "2")
                put("appName", "App")
                put("title", "Second")
                put("time", 2345L)
            }
        }
        plugin.onPacketReceived(second)
        assertEquals(1, plugin.state.value.notifications.size)
        assertEquals("Second", plugin.state.value.notifications.single().title)
    }

    @Test
    fun smsResponseIsParsed() {
        val plugin = createPlugin()
        val packet = NetworkPacket(RecentInfoPlugin.PACKET_TYPE_RECENT_SMS)
        packet["messages"] = buildJsonArray {
            addJsonObject {
                put("addresses", buildJsonArray {
                    addJsonObject { put("address", "10086") }
                })
                put("body", "Hello")
                put("date", 1234L)
                put("type", 1)
                put("read", 1)
            }
        }

        plugin.onPacketReceived(packet)

        val item = plugin.state.value.sms.single()
        assertEquals(listOf("10086"), item.addresses)
        assertEquals("Hello", item.body)
        assertTrue(item.isIncoming)
        assertTrue(item.read)
        assertFalse(plugin.state.value.loading)
    }
}
