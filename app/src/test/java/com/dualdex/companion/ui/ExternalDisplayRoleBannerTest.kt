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
        companionOn: Int? = null,
        role: ExternalMonitorRole = ExternalMonitorRole.COMPANION,
        handheld: Boolean = false
    ) = resolve(host, displays.toList(), labels, companionOn, role, handheld)

    @Test
    fun `connecting a monitor names it and states where the companion really is`() {
        val controller = ExternalDisplayBannerController()
        assertNull(controller.show(phone))

        val companionOut = requireNotNull(controller.show(phone, monitor(), companionOn = 2))
        assertEquals("HDMI Screen", companionOut.displayLabel)
        assertEquals("Companion on HDMI Screen", companionOut.roleLabel)
        assertTrue(companionOut.canSwap)

        // The game role only takes the companion back; the game itself is mirrored, never moved.
        val gameOut = requireNotNull(controller.show(phone, monitor(), role = ExternalMonitorRole.GAME))
        assertEquals("Single Window (Mirror / Local)", gameOut.roleLabel)
        assertTrue(gameOut.canSwap)

        assertEquals("External display", controller.show(phone, monitor(4))?.displayLabel)
        assertEquals("Companion on External display", controller.show(phone, monitor(4), companionOn = 4)?.roleLabel)
    }

    @Test
    fun `a presentation that failed or was dismissed is not announced as shown`() {
        val fallback = requireNotNull(
            ExternalDisplayBannerController().show(phone, monitor(), role = ExternalMonitorRole.COMPANION, companionOn = null)
        )
        assertEquals("Single Window (Mirror / Local)", fallback.roleLabel)
        // The role already asks for the companion there, so flipping it would move nothing.
        assertFalse(fallback.canSwap)
    }

    @Test
    fun `no topology ever claims the game is on the monitor`() {
        for (role in ExternalMonitorRole.entries) for (companionOn in listOf(null, 0, 2)) for (host in listOf(0, 2)) {
            val state = requireNotNull(
                ExternalDisplayBannerController().show(phone, monitor(), host = host, companionOn = companionOn, role = role)
            )
            assertFalse(state.roleLabel, state.roleLabel.contains("Game"))
            assertEquals(companionOn != null, state.roleLabel.startsWith("Companion on "))
        }
    }

    @Test
    fun `unreadable displays hide the banner without forgetting a dismissal`() {
        val controller = ExternalDisplayBannerController()
        fun unreadable() = controller.resolve(0, null, labels, 2, ExternalMonitorRole.COMPANION)
        assertNull(unreadable())
        controller.dismiss(requireNotNull(controller.show(phone, monitor())))
        assertNull(unreadable())
        assertNull(controller.show(phone, monitor()))
    }

    @Test
    fun `a dismissed banner stays dismissed when one display's metadata fails to read once`() {
        val controller = ExternalDisplayBannerController()
        var modeFails = false
        fun read() = controller.resolve(0, readDisplaysOrNull {
            listOf(phone, monitor()).onEach { check(it != monitor() || !modeFails) { "no mode" } }
        }, labels, null, ExternalMonitorRole.COMPANION)

        controller.dismiss(requireNotNull(read()))
        modeFails = true
        assertNull(read())
        modeFails = false
        assertNull(read())
        // Really unplugging it still ends the dismissal.
        assertNull(controller.show(phone))
        assertNotNull(read())
    }

    @Test
    fun `one swap flips the role and a second restores it`() {
        val controller = ExternalDisplayBannerController()
        val before = requireNotNull(controller.show(phone, monitor(), companionOn = 2))
        val after = requireNotNull(controller.show(phone, monitor(), role = before.role.toggled()))
        assertEquals(ExternalMonitorRole.GAME, after.role)
        assertEquals(ExternalMonitorRole.COMPANION, after.role.toggled())
    }

    @Test
    fun `dualdex running on the dex desktop reports where the companion is without a swap`() {
        for (role in ExternalMonitorRole.entries) {
            val state = requireNotNull(ExternalDisplayBannerController().show(phone, monitor(3), host = 3, companionOn = 0, role = role))
            assertEquals("Samsung DeX", state.displayLabel)
            assertEquals("Companion on Built-in Screen", state.roleLabel)
            assertFalse(state.canSwap)
            val alone = requireNotNull(ExternalDisplayBannerController().show(phone, monitor(3), host = 3, role = role))
            assertEquals("Single Window (Mirror / Local)", alone.roleLabel)
            assertFalse(alone.canSwap)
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
