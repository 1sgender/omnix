package com.omnix.assistant.agent.memory.v2

import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Расшифровать не удалось: ключ не тот, запись повреждена или подменена. */
class MemoryCryptoException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Шифрование полей памяти. Реализация на устройстве — [AesGcmMemoryCipher] с
 * ключом данных, обёрнутым ключом из Android Keystore ([MemoryKeyManager]).
 */
interface MemoryCipher {
    /** Версия ключа, которым шифруются новые записи. */
    val keyVersion: Int

    fun encrypt(plain: String, field: String): String
    fun decrypt(encoded: String, field: String): String
    fun encryptBytes(plain: ByteArray, field: String): ByteArray
    fun decryptBytes(encoded: ByteArray, field: String): ByteArray

    /** «Слепой» ключ для поиска по равенству без расшифровки (HMAC-SHA256, hex). */
    fun blindIndex(value: String, field: String): String
}

/**
 * AES-256-GCM: на каждую запись — случайный 96-битный nonce из [SecureRandom]
 * (повтор nonce при одном ключе исключён на практике: вероятность коллизии
 * ~2⁻³² после 2³² записей, в памяти телефона их тысячи). Имя поля входит в AAD:
 * значение из одного столбца не расшифруется, если его переставить в другой.
 *
 * Формат: [версия ключа: 1 байт][nonce: 12][шифротекст + тег 16].
 *
 * @param keys версия → пара (ключ данных 32 байта, ключ HMAC 32 байта); новые записи — [keyVersion].
 */
class AesGcmMemoryCipher(
    private val keys: Map<Int, Pair<ByteArray, ByteArray>>,
    override val keyVersion: Int,
    private val random: SecureRandom = SecureRandom()
) : MemoryCipher {

    init {
        require(keys.containsKey(keyVersion)) { "current key version missing" }
        require(keys.values.all { it.first.size == KEY_BYTES && it.second.size == KEY_BYTES }) { "keys must be 256-bit" }
        require(keyVersion in 1..MAX_VERSION) { "key version out of range" }
    }

    override fun encrypt(plain: String, field: String): String =
        Base64.getEncoder().encodeToString(encryptBytes(plain.toByteArray(Charsets.UTF_8), field))

    override fun decrypt(encoded: String, field: String): String {
        val raw = try {
            Base64.getDecoder().decode(encoded)
        } catch (e: IllegalArgumentException) {
            throw MemoryCryptoException("not base64", e)
        }
        return String(decryptBytes(raw, field), Charsets.UTF_8)
    }

    override fun encryptBytes(plain: ByteArray, field: String): ByteArray {
        val (dataKey, _) = keys.getValue(keyVersion)
        val nonce = ByteArray(NONCE_BYTES).also { random.nextBytes(it) }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(dataKey, "AES"), GCMParameterSpec(TAG_BITS, nonce))
        cipher.updateAAD(aad(field, keyVersion))
        val body = cipher.doFinal(plain)
        return ByteBuffer.allocate(1 + NONCE_BYTES + body.size).put(keyVersion.toByte()).put(nonce).put(body).array()
    }

    override fun decryptBytes(encoded: ByteArray, field: String): ByteArray {
        if (encoded.size < 1 + NONCE_BYTES + TAG_BITS / 8) throw MemoryCryptoException("too short")
        val version = encoded[0].toInt() and 0xFF
        val (dataKey, _) = keys[version] ?: throw MemoryCryptoException("unknown key version $version")
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(dataKey, "AES"), GCMParameterSpec(TAG_BITS, encoded, 1, NONCE_BYTES))
            cipher.updateAAD(aad(field, version))
            cipher.doFinal(encoded, 1 + NONCE_BYTES, encoded.size - 1 - NONCE_BYTES)
        } catch (e: GeneralSecurityException) {
            throw MemoryCryptoException("decrypt failed", e)
        }
    }

    /** Версия ключа записи без расшифровки — для перешифровки при ротации. */
    fun versionOf(encoded: ByteArray): Int = if (encoded.isEmpty()) -1 else encoded[0].toInt() and 0xFF

    override fun blindIndex(value: String, field: String): String {
        // Слепые ключи считаются ключом первой версии: иначе после ротации старые записи не находились бы.
        val macKey = keys.getValue(keys.keys.min()).second
        val mac = Mac.getInstance(MAC)
        mac.init(SecretKeySpec(macKey, MAC))
        mac.update(field.toByteArray(Charsets.UTF_8))
        mac.update(0)
        val bytes = mac.doFinal(value.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }
    }

    private fun aad(field: String, version: Int): ByteArray = "omnix-memory:v$version:$field".toByteArray(Charsets.UTF_8)

    companion object {
        const val KEY_BYTES = 32
        private const val NONCE_BYTES = 12
        private const val TAG_BITS = 128
        private const val MAX_VERSION = 255
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val MAC = "HmacSHA256"

        /** Новая пара ключей (данные + HMAC) из криптостойкого генератора. */
        fun newKeyMaterial(random: SecureRandom = SecureRandom()): Pair<ByteArray, ByteArray> =
            ByteArray(KEY_BYTES).also { random.nextBytes(it) } to ByteArray(KEY_BYTES).also { random.nextBytes(it) }
    }
}
