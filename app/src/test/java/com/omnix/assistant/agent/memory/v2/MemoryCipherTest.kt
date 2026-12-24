package com.omnix.assistant.agent.memory.v2

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class MemoryCipherTest {

    private val v1 = AesGcmMemoryCipher.newKeyMaterial()
    private val cipher = AesGcmMemoryCipher(mapOf(1 to v1), 1)

    private fun throwsCrypto(block: () -> Unit): Boolean = try {
        block()
        false
    } catch (e: MemoryCryptoException) {
        true
    }

    @Test
    fun `round trip and fresh nonce every time`() {
        val a = cipher.encrypt("Место жительства: Мары", "text")
        val b = cipher.encrypt("Место жительства: Мары", "text")
        assertNotEquals(a, b)
        assertEquals("Место жительства: Мары", cipher.decrypt(a, "text"))
        assertFalse(String(Base64.getDecoder().decode(a), Charsets.UTF_8).contains("Мары"))
    }

    @Test
    fun `tampering and wrong column are rejected`() {
        val enc = Base64.getDecoder().decode(cipher.encrypt("Аман", "object"))
        val tampered = enc.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }
        assertTrue(throwsCrypto { cipher.decryptBytes(tampered, "object") })
        // Значение из одного столбца не читается как другой (имя поля — в AAD).
        assertTrue(throwsCrypto { cipher.decryptBytes(enc, "text") })
        assertTrue(throwsCrypto { cipher.decrypt("not base64 ***", "text") })
        assertTrue(throwsCrypto { cipher.decryptBytes(ByteArray(5), "text") })
    }

    @Test
    fun `other key cannot read`() {
        val other = AesGcmMemoryCipher(mapOf(1 to AesGcmMemoryCipher.newKeyMaterial()), 1)
        assertTrue(throwsCrypto { other.decrypt(cipher.encrypt("секрет", "text"), "text") })
    }

    @Test
    fun `rotation keeps old records readable and blind index stable`() {
        val old = cipher.encrypt("Мары", "object")
        val rotated = AesGcmMemoryCipher(mapOf(1 to v1, 2 to AesGcmMemoryCipher.newKeyMaterial()), 2)
        assertEquals("Мары", rotated.decrypt(old, "object"))
        val fresh = Base64.getDecoder().decode(rotated.encrypt("Мары", "object"))
        assertEquals(2, rotated.versionOf(fresh))
        assertEquals(cipher.blindIndex("user", "subject"), rotated.blindIndex("user", "subject"))
        assertTrue(throwsCrypto { cipher.decryptBytes(fresh, "object") })
    }

    @Test
    fun `blind index is deterministic, keyed and per field`() {
        assertEquals(cipher.blindIndex("project:omnix", "subject"), cipher.blindIndex("project:omnix", "subject"))
        assertNotEquals(cipher.blindIndex("project:omnix", "subject"), cipher.blindIndex("project:omnix", "object"))
        val other = AesGcmMemoryCipher(mapOf(1 to AesGcmMemoryCipher.newKeyMaterial()), 1)
        assertNotEquals(cipher.blindIndex("user", "subject"), other.blindIndex("user", "subject"))
        assertEquals(64, cipher.blindIndex("user", "subject").length)
    }
}
