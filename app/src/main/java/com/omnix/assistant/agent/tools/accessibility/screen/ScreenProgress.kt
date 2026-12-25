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

    internal fun begin() {
        interrupted = false
    }

    internal fun onStep(number: Int, total: Int, step: ScreenStep) {
        _step.value = ScreenRunStep(number, total, step)
    }

    internal fun end() {
        _step.value = null
    }

    fun stop() {
        if (_step.value != null) interrupted = true
    }
}
