package com.omnix.assistant.agent.memory.v2.store

import android.content.Context
import android.util.Log
import com.omnix.assistant.agent.journal.FileJournalStorage
import com.omnix.assistant.agent.journal.JournalStorage
import com.omnix.assistant.agent.memory.v2.MemoryCryptoException
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Дневник дня — зашифрованный тем же ключом памяти (AES-256-GCM, ключ из
 * Android Keystore). Открытый файл прежних версий читается один раз,
 * переписывается зашифрованным и удаляется.
 *
 * Если ключ недоступен, дневник не теряется: работает прежний открытый файл
 * ([FileJournalStorage]), пока ключ не вернётся или память не очистят.
 */
@Singleton
class EncryptedJournalStorage @Inject constructor(
    @ApplicationContext context: Context,
    private val plain: FileJournalStorage,
    private val keys: MemoryKeyManager
) : JournalStorage {

    private val file = File(File(context.filesDir, "journal"), "entries.enc")
    private val legacy = File(File(context.filesDir, "journal"), "entries.json")

    override fun load(): String? {
        val cipher = try {
            keys.cipher()
        } catch (e: MemoryKeyUnavailableException) {
            return plain.load()
        }
        if (file.exists()) {
            return try {
                cipher.decrypt(file.readText(), FIELD)
            } catch (e: MemoryCryptoException) {
                Log.w(TAG, "journal unreadable: ${e.message}")
                null
            } catch (e: java.io.IOException) {
                null
            }
        }
        val old = plain.load() ?: return null
        save(old)
        return old
    }

    override fun save(json: String) {
        val cipher = try {
            keys.cipher()
        } catch (e: MemoryKeyUnavailableException) {
            plain.save(json)
            return
        }
        try {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "entries.enc.tmp")
            tmp.writeText(cipher.encrypt(json, FIELD))
            if (!tmp.renameTo(file)) {
                file.writeText(cipher.encrypt(json, FIELD))
                tmp.delete()
            }
            // Открытая копия больше не нужна: дневник — личное.
            if (legacy.exists()) legacy.delete()
        } catch (e: java.io.IOException) {
            Log.w(TAG, "journal save failed: ${e.javaClass.simpleName}")
        }
    }

    private companion object {
        const val TAG = "OmnixJournal"
        const val FIELD = "journal"
    }
}
