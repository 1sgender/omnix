package com.omnix.assistant.core.security

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.omnix.assistant.core.crash.CrashCapture

/**
 * Зашифрованные настройки, которые открываются на холодном старте.
 *
 * Хранилище ключей телефона иногда портится (обновление прошивки, сбой
 * Keystore — известно на Samsung): файл больше не расшифровывается, и
 * создание падало в конструкторе синглтона — приложение вылетало на каждом
 * запуске, помогала только переустановка. Теперь испорченный файл
 * сбрасывается и создаётся заново: токен и кэш лицензии теряются, человек
 * активирует снова (или наушники OMNIX активируют сами). Это лучше вечного
 * вылета. Если не открылось и после сброса — ошибка уходит дальше, как раньше.
 */
object SecurePrefs {

    fun open(context: Context, name: String): SharedPreferences = openOrReset(
        open = { create(context, name) },
        reset = { context.deleteSharedPreferences(name) },
        onFailure = { error -> CrashCapture.recordHandled("secure prefs $name", error) }
    )

    private fun create(context: Context, name: String): SharedPreferences {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        return EncryptedSharedPreferences.create(
            context,
            name,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }
}

/**
 * Открыть; при ошибке — сообщить, сбросить и открыть ещё раз (один раз).
 * Вторая ошибка не глотается.
 */
internal fun <T> openOrReset(open: () -> T, reset: () -> Unit, onFailure: (Exception) -> Unit): T =
    try {
        open()
    } catch (e: Exception) {
        onFailure(e)
        reset()
        open()
    }
