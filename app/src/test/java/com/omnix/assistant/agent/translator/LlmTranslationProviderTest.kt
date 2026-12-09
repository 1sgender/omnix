package com.omnix.assistant.agent.translator

import com.omnix.assistant.agent.decision.CloudPairAccess
import com.omnix.assistant.agent.decision.CloudUse
import com.omnix.assistant.core.network.NetworkMonitor
import com.omnix.assistant.domain.repository.AIRepository
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A7-10: облачный переводчик, закрытый без наушников OMNIX, не выдаёт это за «нет интернета».
 */
class LlmTranslationProviderTest {

    private val network: NetworkMonitor = mockk()
    private val chatOnly = CloudPairAccess { use -> if (use == CloudUse.CHAT) null else "Подключите наушники OMNIX." }

    private fun provider(access: CloudPairAccess) = LlmTranslationProvider(mockk<AIRepository>(), network, access)

    @Test
    fun `online without earbuds reports the pair message`() = runBlocking {
        every { network.isCurrentlyOnline() } returns true
        val cloud = provider(chatOnly)

        assertEquals(TranslationResult.Error("Подключите наушники OMNIX."), cloud.unavailableResult())
        assertEquals(TranslationResult.Error("Подключите наушники OMNIX."), cloud.translate("Hello", "en", "ru"))
    }

    @Test
    fun `offline reports missing network`() = runBlocking {
        every { network.isCurrentlyOnline() } returns false
        val cloud = provider(chatOnly)

        assertTrue(cloud.unavailableResult() is TranslationResult.NetworkRequired)
        assertTrue(cloud.translate("Hello", "en", "ru") is TranslationResult.NetworkRequired)
    }
}
