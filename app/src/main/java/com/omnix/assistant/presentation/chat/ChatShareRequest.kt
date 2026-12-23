package com.omnix.assistant.presentation.chat

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.IntentCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate

/**
 * «Поделиться → OMNIX» из другого приложения: текст, фото или файл ложится в
 * поле ввода чата. Отправляет только сам пользователь: чужое приложение не
 * должно уметь отдавать OMNIX команды.
 */
object ChatShareRequest {

    data class Shared(val text: String?, val file: Uri?, val isImage: Boolean)

    private val _pending = MutableStateFlow<Shared?>(null)
    val pending: StateFlow<Shared?> = _pending.asStateFlow()

    fun consume(): Shared? = _pending.getAndUpdate { null }

    /** @return true, если интент был «Поделиться» и его содержимое принято. */
    fun accept(context: Context, intent: Intent?): Boolean {
        if (intent?.action != Intent.ACTION_SEND) return false
        val file = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
            ?.takeIf { isForeignContent(context, it) }
        val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.trim()?.take(MAX_TEXT_CHARS)
        // Поворот экрана и возврат из недавних не должны приложить то же самое ещё раз.
        intent.action = Intent.ACTION_MAIN
        intent.removeExtra(Intent.EXTRA_STREAM)
        intent.removeExtra(Intent.EXTRA_TEXT)
        if (file == null && text.isNullOrEmpty()) return false
        _pending.value = Shared(
            text = text?.takeIf { it.isNotEmpty() },
            file = file,
            isImage = intent.type.orEmpty().startsWith("image/")
        )
        return true
    }

    /**
     * Только content:// чужого приложения. file:// и собственный провайдер
     * отдали бы в чат внутренние файлы OMNIX по чужой просьбе.
     */
    private fun isForeignContent(context: Context, uri: Uri): Boolean =
        uri.scheme == "content" && uri.authority?.startsWith(context.packageName) != true

    private const val MAX_TEXT_CHARS = 20_000
}
