package com.omnix.assistant.agent.fast

import com.omnix.assistant.agent.journal.JournalVoiceCommand
import com.omnix.assistant.agent.messages.MessengerVoiceCommand
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Сотни живых фраз: команды должны выполняться, обычная речь и вопросы — уходить к ИИ.
 * Порядок проверки тот же, что в ExecutionDecisionEngine: дневник → мессенджеры → SMS →
 * быстрые команды. Корпус: src/test/resources/fastcommands/corpus.tsv.
 */
class FastCommandCorpusTest {

    private val router = FastCommandRouter()

    private fun decide(raw: String): String {
        val text = CommandText.normalize(raw)
        if (JournalVoiceCommand.parse(text) != null) return "journal"
        if (MessengerVoiceCommand.parse(text) != null) return "messenger"
        if (SmsCommandParser.parse(text) != null) return "sms"
        return when (val result = router.route(text)) {
            is FastRouteResult.HandledLocally -> result.toolCall?.toolId ?: "local"
            FastRouteResult.ForwardToLlm -> "llm"
        }
    }

    @Test
    fun `every phrase in the corpus is routed as expected`() {
        val stream = javaClass.classLoader!!.getResourceAsStream("fastcommands/corpus.tsv")
        val lines = stream!!.bufferedReader(Charsets.UTF_8).readLines()
            .filter { it.isNotBlank() && !it.startsWith("#") }
        assertTrue("корпус пуст", lines.size > 300)
        val wrong = lines.mapNotNull { line ->
            val (expected, phrase) = line.split('\t', limit = 2)
            val got = decide(phrase)
            if (got == expected) null else "«$phrase»: ждали $expected, вышло $got"
        }
        assertTrue("Неверный маршрут у ${wrong.size} фраз:\n" + wrong.joinToString("\n"), wrong.isEmpty())
    }

    @Test
    fun `say rule keeps the phrase the owner asked for`() {
        assertEquals("Сэр салам", automationPhrase("когда подключу наушники скажи сэр салам"))
        assertEquals("Сэр, салам", automationPhrase("Омни, когда подключатся наушники, говори «Сэр, салам»."))
        assertEquals("Салам!", automationPhrase("при подключении наушников поздоровайся"))
        assertEquals(null, automationPhrase("когда подключу наушники включи музыку"))
    }

    @Test
    fun `wake word and trailing dot are removed but case is kept`() {
        assertTrue(CommandText.normalize("Омни, позвони Маме.") == "позвони Маме")
        assertTrue(CommandText.normalize("разбуди меня в семь") == "разбуди меня в 7")
        assertTrue(CommandText.normalize("таймер на двадцать пять минут") == "таймер на 25 минут")
        assertTrue(CommandText.normalize("в семь вечера кино") == "в семь вечера кино")
        assertTrue(CommandText.normalize("Омнибус приехал") == "Омнибус приехал")
    }
}
