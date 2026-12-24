package com.omnix.assistant.agent.memory.copy

import android.content.Context
import com.omnix.assistant.agent.memory.v2.MemoryCryptoException
import com.omnix.assistant.agent.memory.v2.store.MemoryKeyManager
import com.omnix.assistant.agent.memory.v2.store.MemoryKeyUnavailableException
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** Что OMNIX помнит о копиях. */
interface CopyNotes {
    /** Решение владельца 24.12.2026: копия включена с самого начала. */
    var enabled: Boolean

    /** Код или свой пароль; null — ещё не придуман или ключ телефона недоступен. */
    var code: String?

    /** Человек записал код или поставил свой пароль. */
    var codeSaved: Boolean

    /** Файл в облаке, который выбрал человек. */
    var cloud: String?
    var cloudFailed: Boolean

    /** Файлы, из которых возвращали память: разрешённое удаление стирает и их. */
    var opened: Set<String>
    var phoneAt: Long
    var cloudAt: Long

    /** Отпечаток содержимого последней копии: без изменений облако не трогаем. */
    var phonePrint: String?
    var cloudPrint: String?

    /** Память стёрли, а копии ещё со стёртым. */
    var eraseDue: Boolean

    /** Предложение вернуть память больше не показывать. */
    var offerClosed: Boolean

    /** До этого времени про код не напоминать. */
    var remindAfter: Long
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

    override var codeSaved: Boolean
        get() = prefs.getBoolean("code_saved", false)
        set(value) = prefs.edit().putBoolean("code_saved", value).apply()

    override var cloud: String?
        get() = prefs.getString("cloud", null)
        set(value) = prefs.edit().putString("cloud", value).apply()

    override var cloudFailed: Boolean
        get() = prefs.getBoolean("cloud_failed", false)
        set(value) = prefs.edit().putBoolean("cloud_failed", value).apply()

    override var opened: Set<String>
        get() = prefs.getStringSet("opened", null)?.toSet().orEmpty()
        set(value) = prefs.edit().putStringSet("opened", value).apply()

    override var phoneAt: Long
        get() = prefs.getLong("phone_at", 0)
        set(value) = prefs.edit().putLong("phone_at", value).apply()

    override var cloudAt: Long
        get() = prefs.getLong("cloud_at", 0)
        set(value) = prefs.edit().putLong("cloud_at", value).apply()

    override var phonePrint: String?
        get() = prefs.getString("phone_print", null)
        set(value) = prefs.edit().putString("phone_print", value).apply()

    override var cloudPrint: String?
        get() = prefs.getString("cloud_print", null)
        set(value) = prefs.edit().putString("cloud_print", value).apply()

    override var eraseDue: Boolean
        get() = prefs.getBoolean("erase_due", false)
        set(value) = prefs.edit().putBoolean("erase_due", value).apply()

    override var offerClosed: Boolean
        get() = prefs.getBoolean("offer_closed", false)
        set(value) = prefs.edit().putBoolean("offer_closed", value).apply()

    override var remindAfter: Long
        get() = prefs.getLong("remind_after", 0)
        set(value) = prefs.edit().putLong("remind_after", value).apply()

    private companion object {
        const val CODE = "copy-code"
    }
}
