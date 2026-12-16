package com.omnix.assistant.agent.memory.v2.store

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import com.omnix.assistant.agent.memory.v2.AesGcmMemoryCipher
import com.omnix.assistant.agent.memory.v2.MemoryCipher
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

/** Ключ памяти недоступен (Keystore сброшен прошивкой, файл ключа повреждён). Данные не трогаются. */
class MemoryKeyUnavailableException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Ключи памяти: ключ данных (AES-256 + HMAC, 64 байта на версию) хранится на
 * диске только в обёрнутом виде — зашифрованным неэкспортируемым ключом
 * AES-256-GCM из Android Keystore. Ключ Keystore не покидает защищённое
 * хранилище телефона и в резервную копию не попадает: на новом телефоне
 * создаётся свой.
 *
 * Если Keystore перестал открывать ключ, память НЕ сбрасывается молча:
 * [cipher] бросает [MemoryKeyUnavailableException], приложение работает без
 * долгосрочной памяти, а пользователь может восстановить её из резервной
 * копии или явно очистить ([resetAfterUserConfirmation]).
 */
@Singleton
class MemoryKeyManager @Inject constructor(@ApplicationContext private val context: Context) {

    private val lock = Any()
    @Volatile private var cached: AesGcmMemoryCipher? = null

    private val keyringFile: File get() = File(File(context.noBackupFilesDir, DIR), KEYRING)

    fun cipher(): MemoryCipher = synchronized(lock) {
        cached?.let { return it }
        val kek = keystoreKey()
        val ring = readKeyring(kek) ?: createKeyring(kek)
        AesGcmMemoryCipher(ring.keys, ring.current).also { cached = it }
    }

    /**
     * Новая версия ключа данных; старые остаются для расшифровки, пока
     * [RoomMemoryStore.reencryptOldRows] не перепишет записи.
     */
    fun rotate(): Int = synchronized(lock) {
        val kek = keystoreKey()
        val ring = readKeyring(kek) ?: createKeyring(kek)
        val next = ring.current + 1
        val keys = ring.keys + (next to AesGcmMemoryCipher.newKeyMaterial())
        writeKeyring(kek, Keyring(keys, next))
        cached = AesGcmMemoryCipher(keys, next)
        next
    }

    /** Только после явного «Очистить память»: старые записи без ключа уже не прочитать. */
    fun resetAfterUserConfirmation() = synchronized(lock) {
        cached = null
        keyringFile.delete()
        runCatching { KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }.deleteEntry(ALIAS) }
    }

    private data class Keyring(val keys: Map<Int, Pair<ByteArray, ByteArray>>, val current: Int)

    private fun keystoreKey(): SecretKey {
        try {
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
            if (keyringFile.exists()) {
                // Ключ пропал, а обёрнутые данные остались: новый ключ их не откроет — не создаём его поверх.
                throw MemoryKeyUnavailableException("keystore key lost")
            }
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            generator.init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(KEK_BITS)
                    .setRandomizedEncryptionRequired(true)
                    .build()
            )
            return generator.generateKey()
        } catch (e: GeneralSecurityException) {
            throw MemoryKeyUnavailableException("keystore error: ${e.javaClass.simpleName}", e)
        } catch (e: java.io.IOException) {
            throw MemoryKeyUnavailableException("keystore io: ${e.javaClass.simpleName}", e)
        }
    }

    private fun readKeyring(kek: SecretKey): Keyring? {
        if (!keyringFile.exists()) return null
        try {
            val lines = keyringFile.readLines().filter { it.isNotBlank() }
            val current = lines.first().removePrefix("current=").toInt()
            val keys = lines.drop(1).associate { line ->
                val (version, wrapped) = line.split('=', limit = 2)
                val raw = unwrap(kek, Base64.getDecoder().decode(wrapped))
                version.toInt() to (raw.copyOfRange(0, AesGcmMemoryCipher.KEY_BYTES) to raw.copyOfRange(AesGcmMemoryCipher.KEY_BYTES, raw.size))
            }
            return Keyring(keys, current)
        } catch (e: GeneralSecurityException) {
            Log.w(TAG, "keyring unwrap failed: ${e.javaClass.simpleName}")
            throw MemoryKeyUnavailableException("keyring unwrap failed", e)
        } catch (e: RuntimeException) {
            Log.w(TAG, "keyring corrupted: ${e.javaClass.simpleName}")
            throw MemoryKeyUnavailableException("keyring corrupted", e)
        }
    }

    private fun createKeyring(kek: SecretKey): Keyring {
        val ring = Keyring(mapOf(1 to AesGcmMemoryCipher.newKeyMaterial()), 1)
        writeKeyring(kek, ring)
        return ring
    }

    private fun writeKeyring(kek: SecretKey, ring: Keyring) {
        val text = buildString {
            append("current=").append(ring.current).append('\n')
            for ((version, pair) in ring.keys.toSortedMap()) {
                append(version).append('=').append(Base64.getEncoder().encodeToString(wrap(kek, pair.first + pair.second))).append('\n')
            }
        }
        val dir = keyringFile.parentFile ?: throw MemoryKeyUnavailableException("no key dir")
        dir.mkdirs()
        val tmp = File(dir, "$KEYRING.tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(keyringFile)) {
            keyringFile.writeText(text)
            tmp.delete()
        }
    }

    private fun wrap(kek: SecretKey, plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, kek)
        val iv = cipher.iv
        return byteArrayOf(iv.size.toByte()) + iv + cipher.doFinal(plain)
    }

    private fun unwrap(kek: SecretKey, data: ByteArray): ByteArray {
        val ivSize = data[0].toInt()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, kek, GCMParameterSpec(TAG_BITS, data, 1, ivSize))
        return cipher.doFinal(data, 1 + ivSize, data.size - 1 - ivSize)
    }

    private companion object {
        const val TAG = "OmnixMemoryKeys"
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val ALIAS = "omnix_memory_kek_v1"
        const val DIR = "memory"
        const val KEYRING = "keyring"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val KEK_BITS = 256
        const val TAG_BITS = 128
    }
}
