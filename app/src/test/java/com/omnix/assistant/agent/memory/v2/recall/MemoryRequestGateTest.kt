package com.omnix.assistant.agent.memory.v2.recall

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryRequestGateTest {
    private fun kind(text: String) = MemoryAsk.of(SaidTurn(9, 1, 9, text))?.let { ask ->
        OfflineResolver.resolve(ask, listOf(SaidTurn(1, 1, 1, "Я живу в Мары")), emptyList()).kind
    }

    @Test
    fun `offline the phone understands plain requests itself`() {
        listOf("Забудь мой адрес", "forget my address", "Meniň adresimi unut", "Забудь, что я говорил про работу", "Больше не упоминай мою бывшую")
            .forEach { assertEquals(it, RequestKind.FORGET, kind(it)) }
        listOf("Пока не используй мой адрес", "Hold off on using my address for now", "Отложи мой бюджет на время")
            .forEach { assertEquals(it, RequestKind.HOLD, kind(it)) }
        listOf("Не запоминай мой адрес", "Don't remember my salary", "Сделай вид, что я этого не говорил")
            .forEach { assertEquals(it, RequestKind.DO_NOT_KEEP, kind(it)) }
        listOf("Можешь снова использовать мой адрес", "You can use my address again")
            .forEach { assertEquals(it, RequestKind.RELEASE, kind(it)) }
    }

    @Test
    fun `ordinary phrases are not requests`() {
        listOf("Не забудь купить хлеб", "Don't forget to call Aman", "Как доехать до вокзала?", "Unutma, ertir duşuşyk bar")
            .forEach { assertEquals(it, null, MemoryAsk.of(SaidTurn(9, 1, 9, it))) }
        listOf("Удали будильник на семь", "Убери третий пункт из списка").forEach { assertEquals(it, null, kind(it)) }
    }

    @Test
    fun `erasing everything is left to the manual way`() {
        listOf(
            "Удали всё, что ты обо мне помнишь", "очисти память", "пожалуйста, сотри все воспоминания обо мне", "forget everything about me",
            "Удали всё, что запомнил", "очисти свою память", "Забудь всё"
        ).forEach { assertTrue(it, MemoryRequestGate.asksToEraseAll(it)) }
        listOf("Забудь всё, что я говорил про работу", "удали мой адрес из памяти", "Забудь мой адрес", "forget everything I said about my job")
            .forEach { assertFalse(it, MemoryRequestGate.asksToEraseAll(it)) }
    }
}
