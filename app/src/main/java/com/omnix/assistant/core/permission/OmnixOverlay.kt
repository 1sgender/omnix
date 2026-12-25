package com.omnix.assistant.core.permission

import android.graphics.Rect
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Капсула OMNIX поверх приложений — для тех, кто сам её не рисует. */
object OmnixOverlay {
    private val _hidden = MutableStateFlow(false)
    val hidden: StateFlow<Boolean> = _hidden.asStateFlow()

    /** Окно с разрешением «Поверх других приложений» на экране: с ним Android даёт открывать приложения из фона. */
    @Volatile
    var allowsLaunch: Boolean = false

    /** Где капсула на экране сейчас; null — её нет. */
    @Volatile
    var bounds: Rect? = null

    /** На снимке экрана капсулы быть не должно. Android делает снимок не сразу после команды. */
    suspend fun <T> outOfScreenshot(block: suspend () -> T): T = whileHidden { block().also { delay(CAPTURE_MS) } }

    /** Нажатие в точку под капсулой попало бы в неё саму — на этот миг она уходит. */
    suspend fun <T> outOfTheWay(x: Float, y: Float, block: suspend () -> T): T =
        if (bounds?.contains(x.toInt(), y.toInt()) == true) whileHidden(block) else block()

    private suspend fun <T> whileHidden(block: suspend () -> T): T {
        _hidden.value = true
        try {
            delay(GONE_MS)
            return block()
        } finally {
            _hidden.value = false
        }
    }

    private const val GONE_MS = 120L
    private const val CAPTURE_MS = 600L
}
