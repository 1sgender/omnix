package com.omnix.assistant.presentation.launch

import com.omnix.assistant.core.license.LicenseInfo
import com.omnix.assistant.core.license.LicenseRefreshResult
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Запуск ждёт сервер только пока в процессе нет ни одного вердикта. */
class LaunchGateTest {

    @Test
    fun `unreachable server blocks a fresh process`() {
        assertTrue(licenceGateBlocks(verifiedInProcess = false, result = LicenseRefreshResult.ServiceUnavailable))
        assertTrue(licenceGateBlocks(verifiedInProcess = false, result = LicenseRefreshResult.RateLimited))
    }

    @Test
    fun `unreachable server does not block once verified in this process`() {
        assertFalse(licenceGateBlocks(verifiedInProcess = true, result = LicenseRefreshResult.ServiceUnavailable))
        assertFalse(licenceGateBlocks(verifiedInProcess = true, result = LicenseRefreshResult.RateLimited))
    }

    @Test
    fun `server answers never hold the unreachable screen`() {
        val info = LicenseInfo(isActivated = true)
        listOf(
            LicenseRefreshResult.Valid(info),
            LicenseRefreshResult.OfflineGrace(info),
            LicenseRefreshResult.Expired,
            LicenseRefreshResult.Revoked,
            LicenseRefreshResult.Invalid,
            LicenseRefreshResult.Unauthorized
        ).forEach { result ->
            assertFalse("$result", licenceGateBlocks(verifiedInProcess = false, result = result))
        }
    }
}
