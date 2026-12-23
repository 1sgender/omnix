package com.omnix.assistant.presentation.activation

import com.omnix.assistant.core.license.ActivationResult
import com.omnix.assistant.core.license.LicenseInfo
import com.omnix.assistant.core.license.LicenseManager
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Исключение для отдельного телефона: код от администратора, только в сборке для своих. */
@OptIn(ExperimentalCoroutinesApi::class)
class ActivationCodeTest {
    private val licence = mockk<LicenseManager>(relaxed = true) {
        every { licenseFlow } returns emptyFlow()
        every { getLicenseInfo() } returns mockk<LicenseInfo>(relaxed = true)
        every { isActivatedAndValid() } returns false
    }

    @Before
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun viewModel() = ActivationViewModel(mockk(relaxed = true), licence, mockk(relaxed = true))

    @Test
    fun `customers never get the code entry`() {
        assertTrue(isCodeEntryAllowed("staging"))
        listOf("prod", "production", "dev", "").forEach { assertFalse(it, isCodeEntryAllowed(it)) }
    }

    @Test
    fun `a wrong code explains itself and keeps the app locked`() = runTest {
        coEvery { licence.activateWithCode("111111") } returns ActivationResult.InvalidCode("нет такого кода")
        val vm = viewModel()
        vm.activateWithCode("111111")
        advanceUntilIdle()
        assertEquals("нет такого кода", vm.uiState.value.errorMessage)
        assertFalse(vm.uiState.value.isActivated)
        assertFalse(vm.uiState.value.isLoading)
    }

    @Test
    fun `an empty code is not sent`() = runTest {
        val vm = viewModel()
        vm.activateWithCode("  ")
        advanceUntilIdle()
        coVerify(exactly = 0) { licence.activateWithCode(any()) }
    }
}
