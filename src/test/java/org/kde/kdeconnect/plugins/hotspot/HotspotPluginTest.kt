/*
 * SPDX-FileCopyrightText: 2026 KDE Connect contributors
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

package org.kde.kdeconnect.plugins.hotspot

import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.kde.kdeconnect.Device
import org.kde.kdeconnect.DeviceType
import org.kde.kdeconnect.MockContext
import org.kde.kdeconnect_tp.R

class HotspotPluginTest {

    private fun createPlugin(type: DeviceType): HotspotPlugin {
        val plugin = HotspotPlugin()
        val device = mockk<Device> {
            every { deviceType } returns type
            every { deviceId } returns "test-device"
        }
        val context = MockContext.create {
            every { getString(any()) } returns "STRING"
        }
        plugin.setContext(context, device)
        return plugin
    }

    @Test
    fun buttonIsShownForPhone() {
        val buttons = createPlugin(DeviceType.PHONE).getUiButtons()

        assertEquals(1, buttons.size)
        assertEquals("STRING", buttons.single().name)
        assertEquals(R.drawable.ic_hotspot_24dp, buttons.single().iconRes)
    }

    @Test
    fun buttonIsHiddenForNonPhone() {
        assertTrue(createPlugin(DeviceType.DESKTOP).getUiButtons().isEmpty())
        assertTrue(createPlugin(DeviceType.TABLET).getUiButtons().isEmpty())
        assertTrue(createPlugin(DeviceType.TV).getUiButtons().isEmpty())
    }

    @Test
    fun advertisesBothPacketDirections() {
        val plugin = HotspotPlugin()
        assertTrue(plugin.supportedPacketTypes.contains(HotspotPlugin.PACKET_TYPE_HOTSPOT_REQUEST))
        assertTrue(plugin.supportedPacketTypes.contains(HotspotPlugin.PACKET_TYPE_HOTSPOT))
        assertTrue(plugin.outgoingPacketTypes.contains(HotspotPlugin.PACKET_TYPE_HOTSPOT_REQUEST))
        assertTrue(plugin.outgoingPacketTypes.contains(HotspotPlugin.PACKET_TYPE_HOTSPOT))
    }
}
