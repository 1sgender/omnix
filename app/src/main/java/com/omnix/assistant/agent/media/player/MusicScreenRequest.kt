package com.omnix.assistant.agent.media.hinlen

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Открыть полноэкранный плеер: из мини-плеера, из уведомления и с карточки плеера
 * в шторке / на экране блокировки (владелец 13.12: «нажимаешь на панель — плеер на весь экран»).
 */
object MusicScreenRequest {

    const val EXTRA_OPEN_PLAYER = "com.omnix.assistant.music.OPEN_PLAYER"

    private val _open = MutableStateFlow(false)
    val open: StateFlow<Boolean> = _open.asStateFlow()

    fun request() {
        _open.value = true
    }

    fun dismiss() {
        _open.value = false
    }

    /** Приложение уже открыто — экран приходит в onNewIntent, а не создаётся заново (чат не сбрасывается). */
    fun pendingIntent(context: Context): PendingIntent? {
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return null
        launch.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(EXTRA_OPEN_PLAYER, true)
        return PendingIntent.getActivity(
            context, REQUEST_CODE, launch, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    private const val REQUEST_CODE = 7421
}
