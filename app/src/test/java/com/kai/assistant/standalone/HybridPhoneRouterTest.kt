package com.kai.assistant.standalone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HybridPhoneRouterTest {

    @Test
    fun standaloneModeRoutesNonWindowsToBrain() {
        val d = resolvePhoneFirstRoute(
            standalonePhoneMode = true,
            windowsOnly = false,
            laptopReachable = false,
            hasStandaloneBrain = true,
        )
        assertEquals(PhoneRouteTarget.STANDALONE_BRAIN, d.target)
        assertNull(d.message)
    }

    @Test
    fun windowsOnlyOfflineReturnsLaptopMessage() {
        val d = resolvePhoneFirstRoute(
            standalonePhoneMode = true,
            windowsOnly = true,
            laptopReachable = false,
            hasStandaloneBrain = true,
        )
        assertEquals(PhoneRouteTarget.PC_BRIDGE, d.target)
        assertEquals(LAPTOP_OFFLINE, d.message)
    }

    @Test
    fun windowsOnlyOnlineUsesPcBridge() {
        val d = resolvePhoneFirstRoute(
            standalonePhoneMode = true,
            windowsOnly = true,
            laptopReachable = true,
            hasStandaloneBrain = true,
        )
        assertEquals(PhoneRouteTarget.PC_BRIDGE, d.target)
        assertNull(d.message)
    }

    @Test
    fun detectsWindowsOnlyLabels() {
        assertTrue(isWindowsOnlyIntent("Arena Hub launch puzzle"))
        assertTrue(isWindowsOnlyIntent("win:open notepad"))
        assertTrue(isWindowsOnlyIntent("desktop file copy"))
    }
}
