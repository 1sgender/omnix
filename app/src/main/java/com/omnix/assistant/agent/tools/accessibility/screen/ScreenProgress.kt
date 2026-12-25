package com.omnix.assistant.agent.tools.accessibility.screen

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/** Какой шаг идёт сейчас: это видно в капсуле поверх приложений. */
data class ScreenRunStep(val number: Int, val total: Int, val step: ScreenStep)

/**
 * Связь исполнителя шагов с капсулой: капсула показывает шаг и останавливает работу — кнопкой или
 * как только человек сам коснулся экрана.
 */
@Singleton
class ScreenProgress @Inject constructor() {
    private val _step = MutableStateFlow<ScreenRunStep?>(null)
    val step: StateFlow<ScreenRunStep?> = _step.asStateFlow()

    @Volatile
    internal var interrupted: Boolean = false
        private set

    /** Нажимаем сами: такое касание — не вмешательство человека. */
    @Volatile
    private var ownTouch: Boolean = false

    @Volatile
    private var ownTouchEndedAt: Long? = null

    internal fun begin() {
        interrupted = false
        ownTouch = false
        ownTouchEndedAt = null
    }

    internal fun onStep(number: Int, total: Int, step: ScreenStep) {
        _step.value = ScreenRunStep(number, total, step)
    }

    internal fun end() {
        _step.value = null
    }

    internal suspend fun <T> touching(block: suspend () -> T): T {
        ownTouch = true
        try {
            return block()
        } finally {
            ownTouchEndedAt = System.nanoTime()
            ownTouch = false
        }
    }

    /** Весть о нашем же касании приходит капсуле с опозданием: сразу после него она не считается. */
    fun onUserTouch() {
        val late = ownTouchEndedAt?.let { System.nanoTime() - it < LATE_NOTICE_NS } ?: false
        if (!ownTouch && !late) stop()
    }

    fun stop() {
        if (_step.value != null) interrupted = true
    }

    private companion object {
        const val LATE_NOTICE_NS = 150_000_000L
    }
}
