package com.omnix.assistant.agent.pc

import android.content.Context
import android.content.SharedPreferences
import com.omnix.assistant.core.security.SecurePrefs
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** Подключённый компьютер. [key] знают только он и этот телефон. */
data class PcDevice(val id: String, val name: String, val phoneId: String, val key: String, val host: String, val port: Int) {
    /** Без ключа: для логов. */
    override fun toString(): String = "PcDevice($name @ $host:$port)"
}

/** Где лежит подключённый компьютер (за интерфейсом — для JVM-тестов). */
interface PcStore {
    fun load(): PcDevice?
    fun save(device: PcDevice)
    fun clear()

    /** Проект Claude Code, выбранный на экране «Компьютер». */
    var project: String?

    /** Последнее задание, итог которого уже показан в чате. */
    var shownJob: String?

    class InMemory(private var device: PcDevice? = null) : PcStore {
        override fun load(): PcDevice? = device
        override fun save(device: PcDevice) {
            this.device = device
        }
        override fun clear() {
            device = null
            project = null
            shownJob = null
        }
        override var project: String? = null
        override var shownJob: String? = null
    }
}

/** В зашифрованных настройках телефона, как пароль почты. */
@Singleton
class SecurePcStore @Inject constructor(@ApplicationContext private val context: Context) : PcStore {

    private val prefs: SharedPreferences by lazy { SecurePrefs.open(context, "omnix_pc") }

    override fun load(): PcDevice? {
        return PcDevice(
            id = prefs.getString(ID, null) ?: return null,
            name = prefs.getString(NAME, null).orEmpty(),
            phoneId = prefs.getString(PHONE_ID, null) ?: return null,
            key = prefs.getString(KEY, null) ?: return null,
            host = prefs.getString(HOST, null) ?: return null,
            port = prefs.getInt(PORT, PcNetwork.PORT)
        )
    }

    override fun save(device: PcDevice) = prefs.edit()
        .putString(ID, device.id)
        .putString(NAME, device.name)
        .putString(PHONE_ID, device.phoneId)
        .putString(KEY, device.key)
        .putString(HOST, device.host)
        .putInt(PORT, device.port)
        .apply()

    override fun clear() = prefs.edit().clear().apply()

    override var project: String?
        get() = prefs.getString(PROJECT, null)
        set(value) = prefs.edit().putString(PROJECT, value).apply()

    override var shownJob: String?
        get() = prefs.getString(SHOWN_JOB, null)
        set(value) = prefs.edit().putString(SHOWN_JOB, value).apply()

    private companion object {
        const val ID = "id"
        const val NAME = "name"
        const val PHONE_ID = "phone_id"
        const val KEY = "key"
        const val HOST = "host"
        const val PORT = "port"
        const val PROJECT = "project"
        const val SHOWN_JOB = "shown_job"
    }
}
