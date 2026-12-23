package com.omnix.assistant.domain.chat

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatConversationStoreTest {

    @Test
    fun `a new chat always gets a new, later id`() {
        val store = ChatConversationStore()
        val first = store.currentId.value

        store.startNew()
        val second = store.currentId.value
        store.startNew()
        val third = store.currentId.value

        assertTrue(second > first)
        assertTrue(third > second)
        assertTrue(first > ChatConversationStore.LEGACY_CONVERSATION_ID)
    }

    @Test
    fun `opening a past chat makes it current`() {
        val store = ChatConversationStore()
        store.open(ChatConversationStore.LEGACY_CONVERSATION_ID)
        assertEquals(ChatConversationStore.LEGACY_CONVERSATION_ID, store.currentId.value)
    }

    @Test
    fun `a new chat after opening an old one never reuses an issued id`() {
        val store = ChatConversationStore()
        val first = store.currentId.value
        store.startNew()
        val second = store.currentId.value

        // В ту же миллисекунду: открыть первый чат и начать новый.
        store.open(first)
        store.startNew()

        assertTrue(store.currentId.value > second)
    }

    private class FakeMemory(var saved: Long? = null) : ChatConversationStore.Memory {
        override fun load(): Long? = saved
        override fun save(conversationId: Long) {
            saved = conversationId
        }
    }

    @Test
    fun `the open chat survives a restart of the process`() {
        val memory = FakeMemory()
        val before = ChatConversationStore(memory).apply { startNew() }.currentId.value

        assertEquals(before, ChatConversationStore(memory).currentId.value)
    }

    @Test
    fun `a remembered chat is not replaced by the latest one`() = runTest {
        val store = ChatConversationStore(FakeMemory(saved = 42L))

        store.resumeLatest { 99L }

        assertEquals(42L, store.currentId.value)
    }

    @Test
    fun `without a remembered chat the latest one is continued and remembered`() = runTest {
        val memory = FakeMemory()
        val store = ChatConversationStore(memory)

        store.resumeLatest { 99L }

        assertEquals(99L, store.currentId.value)
        assertEquals(99L, memory.saved)
    }

    @Test
    fun `earlier pages close when another chat opens`() {
        val store = ChatConversationStore()
        store.showEarlier()
        assertEquals(ChatConversationStore.PAGE_MESSAGES * 2, store.visibleMessages.value)

        store.startNew()

        assertEquals(ChatConversationStore.PAGE_MESSAGES, store.visibleMessages.value)
    }
}
