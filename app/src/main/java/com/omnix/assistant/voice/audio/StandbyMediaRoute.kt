package com.omnix.assistant.voice.audio

/**
 * Микрофон ожидания «Омни» при подключённых наушниках (владелец 2026-12-07: «звук видео
 * в наушниках идёт приглушённым»).
 *
 * Микрофон обычных Bluetooth-наушников работает только в режиме звонка (HFP/SCO), и пока
 * он открыт, любой звук в наушниках идёт узким моно-каналом. Поэтому:
 *  - тихо (ничего не играет): «Омни» слушает микрофон наушника, как раньше;
 *  - играет видео или музыка: режим звонка снимаем, звук идёт в полном качестве (A2DP),
 *    «Омни» слушает микрофон телефона.
 *
 * Переключение SCO занимает около секунды и слышно, поэтому решение принимается не по
 * одному замеру: включить «медиа» — после [onPolls] замеров подряд, выключить — после
 * [offPolls] (паузы между роликами и треками не дёргают маршрут).
 */
class StandbyMediaRoute(
    private val onPolls: Int = 2,
    private val offPolls: Int = 3
) {
    /** true — сейчас маршрут «медиа» (микрофон телефона, звук в полном качестве). */
    var mediaMode: Boolean = false
        private set
    private var streak = 0

    /** Очередной замер «играет ли звук». @return true, если маршрут надо сменить. */
    fun observe(mediaActive: Boolean): Boolean {
        if (mediaActive == mediaMode) {
            streak = 0
            return false
        }
        streak++
        if (streak >= if (mediaActive) onPolls else offPolls) {
            mediaMode = mediaActive
            streak = 0
            return true
        }
        return false
    }

    /**
     * Вход в ожидание: если звук играет сейчас или играл до разговора (плеер ещё не успел
     * продолжить после ответа OMNIX), остаёмся в «медиа» — выключит его [observe].
     */
    fun enterStandby(mediaActive: Boolean): Boolean {
        mediaMode = mediaActive || mediaMode
        streak = 0
        return mediaMode
    }
}
