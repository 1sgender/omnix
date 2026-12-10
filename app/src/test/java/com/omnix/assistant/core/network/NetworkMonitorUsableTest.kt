package com.omnix.assistant.core.network

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Правило «сеть годится для облака»: интернет есть и сеть не заперта страницей входа.
 * Проверка Google (VALIDATED) не требуется — в сетях, где она не проходит, интернет работает.
 */
class NetworkMonitorUsableTest {

    @Test
    fun `network with internet is usable even without google validation`() {
        assertTrue(LiveNetworkMonitor.usable(hasInternet = true, captivePortal = false))
    }

    @Test
    fun `captive portal network is not usable`() {
        assertFalse(LiveNetworkMonitor.usable(hasInternet = true, captivePortal = true))
    }

    @Test
    fun `network without internet capability is not usable`() {
        assertFalse(LiveNetworkMonitor.usable(hasInternet = false, captivePortal = false))
    }
}
