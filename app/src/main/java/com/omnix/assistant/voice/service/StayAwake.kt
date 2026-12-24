package com.omnix.assistant.voice.service

import com.omnix.assistant.voice.orchestrator.OrchestratorMode

/**
 * Нужен ли процессор прямо сейчас. Раньше блокировка сна бралась на всё время жизни службы: телефон
 * не засыпал и с выключенной фразой «Омни», и на паузе, а через 8 часов она кончалась, и «Омни» ночью
 * переставал слышать (аудит 24.12). Кнопка наушника, звонок и напоминание будят телефон сами.
 *
 * @param phraseListens слушает ли телефон «Омни» в ожидании.
 */
internal fun OrchestratorMode.needsCpu(phraseListens: Boolean): Boolean = when (this) {
    OrchestratorMode.PAUSED_CALL_OR_SLEEP -> false
    OrchestratorMode.STANDBY_WAKE_WORD -> phraseListens
    else -> true
}
