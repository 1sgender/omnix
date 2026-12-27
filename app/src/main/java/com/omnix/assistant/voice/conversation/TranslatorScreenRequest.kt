package com.omnix.assistant.voice.conversation

import android.content.Context
import android.content.Intent
import android.util.Log
import com.omnix.assistant.voice.live.LiveMicMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate

/**
 * Голосовая команда «Омни, переводчик» открывает экран переводчика и сразу его запускает
 * (17.12: старый голосовой режим слушал распознавателем Android, тот на телефоне владельца
 * не принимал звук — перевода не было, и «стоп» тоже не слышался).
 */
object TranslatorScreenRequest {

    /** Язык и микрофон, названные в команде; null — оставить выбранные на экране. */
    data class Request(val theirLanguage: String?, val mic: LiveMicMode? = null)

    private val _pending = MutableStateFlow<Request?>(null)
    val pending: StateFlow<Request?> = _pending.asStateFlow()

    fun consume(): Request? = _pending.getAndUpdate { null }

    /** Запрос ждёт экран; приложение выводится на передний план (из службы — по праву наложения). */
    fun open(context: Context, theirLanguage: String?, mic: LiveMicMode? = null): Boolean {
        _pending.value = Request(theirLanguage, mic)
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return false
        launch.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { context.startActivity(launch) }
            .onFailure { Log.w("TranslatorScreenRequest", "cannot open app: ${it.javaClass.simpleName}") }
            .isSuccess
    }
}

/**
 * Микрофон у переводчика: пока он слушает, слушатель «Омни» не включается и не меняет
 * маршрут звука. Раньше звук перевода (как любой плеер) будил проверку маршрута ожидания,
 * она перезапускала wake-word, и тот забирал микрофон посреди разговора (17.12).
 */
object TranslatorMicHold {
    @Volatile
    var held: Boolean = false
}
