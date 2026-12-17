package com.omnix.assistant.agent.translator

import com.omnix.assistant.agent.decision.CloudPairAccess
import com.omnix.assistant.agent.decision.CloudUse
import com.omnix.assistant.core.network.NetworkMonitor
import com.omnix.assistant.domain.repository.AIRepository
import com.omnix.assistant.core.result.Resource
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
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

    /** Перевод идёт ролью переводчика (source = TRANSLATE) с языками и нитью разговора. */
    @Test
    fun `translation asks the server interpreter with languages and context`() = runBlocking {
        every { network.isCurrentlyOnline() } returns true
        val repo = mockk<AIRepository>()
        val context = slot<String>()
        coEvery {
            repo.generateResponse("How much is it?", capture(context), "TRANSLATE", "NORMAL", false, true, any(), any())
        } returns Resource.Success("«Сколько это стоит?»")
        val cloud = LlmTranslationProvider(repo, network, CloudPairAccess.OPEN)

        val result = cloud.translateInContext("How much is it?", "en", "ru", listOf("[ru] Добрый день → [en] Good afternoon"))

        assertEquals(TranslationResult.Success("Сколько это стоит?", "en", "ru", "llm"), result)
        assertTrue(context.captured.startsWith("Source language: English. Target language: Russian."))
        assertTrue(context.captured.contains("- [ru] Добрый день → [en] Good afternoon"))
        coVerify(exactly = 0) { repo.generateResponse(any(), any(), any()) }
    }
}
