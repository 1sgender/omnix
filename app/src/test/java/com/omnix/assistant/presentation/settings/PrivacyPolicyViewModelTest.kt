package com.omnix.assistant.presentation.settings

import com.omnix.assistant.agent.policy.ActionPolicySettings
import com.omnix.assistant.agent.policy.ActionPolicySettingsProvider
import com.omnix.assistant.agent.policy.CallConfirmationPolicy
import com.omnix.assistant.agent.policy.MessagingConfirmationPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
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

/** Когда OMNIX переспрашивает: состояние повторяет сохранённое, каждая правка пишется сразу. */
@OptIn(ExperimentalCoroutinesApi::class)
class PrivacyPolicyViewModelTest {

    private val testDispatcher = StandardTestDispatcher()

    private class FakeProvider(initial: ActionPolicySettings) : ActionPolicySettingsProvider {
        private val state = MutableStateFlow(initial)
        override val settings: StateFlow<ActionPolicySettings> = state.asStateFlow()
        override fun current(): ActionPolicySettings = state.value
        override suspend fun update(transform: (ActionPolicySettings) -> ActionPolicySettings) {
            state.update(transform)
        }
    }

    private val provider = FakeProvider(
        ActionPolicySettings(
            callPolicy = CallConfirmationPolicy.TRUSTED_ONLY,
            messagingPolicy = MessagingConfirmationPolicy.MONEY_ONLY,
            trustedContacts = setOf("Мама")
        )
    )

    @Before
    fun setUp() = Dispatchers.setMain(testDispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun `initial state repeats the stored settings`() = runTest {
        val vm = PrivacyPolicyViewModel(provider)
        advanceUntilIdle()

        val state = vm.uiState.value
        assertEquals(CallConfirmationPolicy.TRUSTED_ONLY, state.callPolicy)
        assertEquals(MessagingConfirmationPolicy.MONEY_ONLY, state.messagingPolicy)
        assertEquals(listOf("Мама"), state.trustedContacts)
    }

    @Test
    fun `one switch turns the question on and off for calls and messages together`() = runTest {
        val vm = PrivacyPolicyViewModel(provider)
        advanceUntilIdle()
        // Спрашивает хотя бы иногда — переключатель включён.
        assertTrue(vm.uiState.value.asksFirst)

        vm.setAsksFirst(false)
        advanceUntilIdle()
        assertFalse(vm.uiState.value.asksFirst)
        assertEquals(CallConfirmationPolicy.NEVER, provider.current().callPolicy)
        assertEquals(MessagingConfirmationPolicy.NEVER, provider.current().messagingPolicy)

        vm.setAsksFirst(true)
        advanceUntilIdle()
        assertTrue(vm.uiState.value.asksFirst)
        assertEquals(CallConfirmationPolicy.ALWAYS, provider.current().callPolicy)
        assertEquals(MessagingConfirmationPolicy.ALWAYS, provider.current().messagingPolicy)
        // Доверенные контакты переключатель не трогает.
        assertEquals(setOf("Мама"), provider.current().trustedContacts)
    }

    @Test
    fun `blank trusted contact is ignored`() = runTest {
        val vm = PrivacyPolicyViewModel(provider)
        advanceUntilIdle()

        vm.addTrustedContact("   ")
        advanceUntilIdle()

        assertEquals(listOf("Мама"), vm.uiState.value.trustedContacts)
    }

    @Test
    fun `duplicate contact is a no-op, new contact appends`() = runTest {
        val vm = PrivacyPolicyViewModel(provider)
        advanceUntilIdle()

        vm.addTrustedContact("Мама")
        advanceUntilIdle()
        assertEquals(listOf("Мама"), vm.uiState.value.trustedContacts)

        vm.addTrustedContact(" +49 170 000 00 00 ")
        advanceUntilIdle()
        assertEquals(listOf("Мама", "+49 170 000 00 00"), vm.uiState.value.trustedContacts)
    }

    @Test
    fun `policy taps write through to the provider`() = runTest {
        val vm = PrivacyPolicyViewModel(provider)
        advanceUntilIdle()

        vm.setCallPolicy(CallConfirmationPolicy.NEVER)
        vm.setMessagingPolicy(MessagingConfirmationPolicy.ALWAYS)
        advanceUntilIdle()

        assertEquals(CallConfirmationPolicy.NEVER, provider.current().callPolicy)
        assertEquals(MessagingConfirmationPolicy.ALWAYS, provider.current().messagingPolicy)
        assertEquals(CallConfirmationPolicy.NEVER, vm.uiState.value.callPolicy)
    }
}
