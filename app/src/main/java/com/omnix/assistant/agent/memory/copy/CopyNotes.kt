package com.omnix.assistant.agent.memory.copy

import android.content.Context
import com.omnix.assistant.agent.memory.v2.MemoryCryptoException
import com.omnix.assistant.agent.memory.v2.store.MemoryKeyManager
import com.omnix.assistant.agent.memory.v2.store.MemoryKeyUnavailableException
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** Что OMNIX помнит о копиях. */
interface CopyNotes {
    /** Решение владельца 24.12.2026: копия включена с самого начала. */
    var enabled: Boolean

    /** Ключ копий, один на аккаунт; null — ещё не придуман или ключ телефона недоступен. */
    var code: String?

    /** Google-аккаунт, в который вошёл человек; null — ещё не входил. */
    var account: String?

    /** Имя копии этого телефона; после переустановки — новое. */
    val phoneId: String
    var accountFailed: Boolean

    /** Файлы, из которых возвращали память: разрешённое удаление стирает и их. */
    var opened: Set<String>
    var phoneAt: Long
    var accountAt: Long

    /** Отпечаток содержимого последней копии: без изменений файл не переписываем. */
    var phonePrint: String?
    var accountPrint: String?

    /** Память стёрли, а копии ещё со стёртым. */
    var eraseDue: Boolean
}

@Singleton
class PhoneCopyNotes @Inject constructor(
    @ApplicationContext context: Context,
    private val keys: MemoryKeyManager
) : CopyNotes {
    private val prefs = context.getSharedPreferences("omnix_memory_copy", Context.MODE_PRIVATE)

    override var enabled: Boolean
        get() = prefs.getBoolean("enabled", true)
        set(value) = prefs.edit().putBoolean("enabled", value).apply()

    override var code: String?
        get() = prefs.getString("code", null)?.let { sealed ->
            try {
                keys.cipher().decrypt(sealed, CODE)
            } catch (_: MemoryKeyUnavailableException) {
                null
            } catch (_: MemoryCryptoException) {
                null
            }
        }
        set(value) {
            val sealed = try {
                value?.let { keys.cipher().encrypt(it, CODE) }
            } catch (_: MemoryKeyUnavailableException) {
                null
            }
            prefs.edit().putString("code", sealed).apply()
        }

    override var account: String?
        get() = prefs.getString("account", null)
        set(value) = prefs.edit().putString("account", value).apply()

    override val phoneId: String
        @Synchronized get() = prefs.getString("phone_id", null)
            ?: UUID.randomUUID().toString().also { prefs.edit().putString("phone_id", it).apply() }

    override var accountFailed: Boolean
        get() = prefs.getBoolean("account_failed", false)
        set(value) = prefs.edit().putBoolean("account_failed", value).apply()

    override var opened: Set<String>
        get() = prefs.getStringSet("opened", null)?.toSet().orEmpty()
        set(value) = prefs.edit().putStringSet("opened", value).apply()

    override var phoneAt: Long
        get() = prefs.getLong("phone_at", 0)
        set(value) = prefs.edit().putLong("phone_at", value).apply()

    override var accountAt: Long
        get() = prefs.getLong("account_at", 0)
        set(value) = prefs.edit().putLong("account_at", value).apply()

    override var phonePrint: String?
        get() = prefs.getString("phone_print", null)
        set(value) = prefs.edit().putString("phone_print", value).apply()

    override var accountPrint: String?
        get() = prefs.getString("account_print", null)
        set(value) = prefs.edit().putString("account_print", value).apply()

    override var eraseDue: Boolean
        get() = prefs.getBoolean("erase_due", false)
        set(value) = prefs.edit().putBoolean("erase_due", value).apply()

    private companion object {
        const val CODE = "copy-code"
    }
}
