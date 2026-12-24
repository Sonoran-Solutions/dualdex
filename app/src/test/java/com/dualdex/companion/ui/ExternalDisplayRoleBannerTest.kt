package com.dualdex.companion.ui

import com.dualdex.DisplayDescriptor
import com.dualdex.adaptive.ExternalMonitorRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExternalDisplayRoleBannerTest {
    private val phone = DisplayDescriptor(0, false, true, 1080, 2400, isBuiltInDisplay = true)
    private val panel = DisplayDescriptor(1, true, false, 1240, 1080, isBuiltInDisplay = true)
    private fun monitor(id: Int = 2) = DisplayDescriptor(id, true, false, 1920, 1080)
    private val labels = mapOf(0 to "Built-in Screen", 2 to "HDMI Screen", 3 to "Samsung DeX", 4 to "  ")

    private fun ExternalDisplayBannerController.show(
        vararg displays: DisplayDescriptor,
        host: Int = 0,
        role: ExternalMonitorRole = ExternalMonitorRole.COMPANION,
        handheld: Boolean = false
    ) = resolve(host, displays.toList(), labels, role, handheld)

    @Test
    fun `connecting a monitor names it and states the current role`() {
        val controller = ExternalDisplayBannerController()
        assertNull(controller.show(phone))

        val companionOut = requireNotNull(controller.show(phone, monitor()))
        assertEquals("HDMI Screen", companionOut.displayLabel)
        assertEquals("Game on Device / Companion on External Display", companionOut.roleLabel)
        assertTrue(companionOut.canSwap)

        val gameOut = requireNotNull(controller.show(phone, monitor(), role = ExternalMonitorRole.GAME))
        assertEquals("Game on External Display / Companion on Device", gameOut.roleLabel)

        assertEquals("External display", controller.show(phone, monitor(4))?.displayLabel)
    }

    @Test
    fun `one swap flips the role and a second restores it`() {
        val controller = ExternalDisplayBannerController()
        val before = requireNotNull(controller.show(phone, monitor()))
        val after = requireNotNull(controller.show(phone, monitor(), role = before.role.toggled()))
        assertEquals(ExternalMonitorRole.GAME, after.role)
        assertEquals(ExternalMonitorRole.COMPANION, after.role.toggled())
    }

    @Test
    fun `dualdex running on the dex desktop reports the fixed role without a swap`() {
        for (role in ExternalMonitorRole.entries) {
            val state = requireNotNull(ExternalDisplayBannerController().show(phone, monitor(3), host = 3, role = role))
            assertEquals("Samsung DeX", state.displayLabel)
            assertEquals(ExternalMonitorRole.GAME, state.role)
            assertFalse(state.canSwap)
        }
    }

    @Test
    fun `built-in dual-screen handhelds stay silent`() {
        for (role in ExternalMonitorRole.entries) for (host in 0..1) {
            assertNull(ExternalDisplayBannerController().show(phone, panel, host = host, role = role))
            assertNull(ExternalDisplayBannerController().show(phone, panel, monitor(), host = host, role = role))
        }
        // Even when the firmware's panel name defeats the built-in detection.
        assertNull(ExternalDisplayBannerController().show(phone, monitor(1), handheld = true))
    }

    @Test
    fun `dismissal lasts until the monitor is unplugged or replaced`() {
        val controller = ExternalDisplayBannerController()
        controller.dismiss(requireNotNull(controller.show(phone, monitor())))
        assertNull(controller.show(phone, monitor()))
        assertNull(controller.show(phone, monitor(), role = ExternalMonitorRole.GAME))

        assertNull(controller.show(phone))
        assertNotNull(controller.show(phone, monitor()))

        controller.dismiss(requireNotNull(controller.show(phone, monitor())))
        assertEquals(3, controller.show(phone, monitor(3))?.displayId)
    }
}
