package com.omnix.assistant.voice.wakeword

/** Что делает детектор «Омни» при запуске прослушивания. */
internal enum class WakeListening {
    /** Слушает и будит OMNIX. */
    NORMAL,

    /** «Омни» выключен на телефоне админа: слушает, не будит, собирает записи для дообучения. */
    SHADOW,

    /** «Омни» выключен: микрофон закрыт, модель не считает. */
    OFF
}

/**
 * Записи для дообучения владелец просил собирать на своём телефоне. У остальных «выключено»
 * значит «не слушает»: иначе микрофон занят круглые сутки, звук комнаты пишется на телефон, а на
 * слабом телефоне детектор занимает почти целое ядро (Alcatel 3L, 23.12).
 */
internal fun wakeListening(enabled: Boolean, isAdmin: Boolean): WakeListening = when {
    enabled -> WakeListening.NORMAL
    isAdmin -> WakeListening.SHADOW
    else -> WakeListening.OFF
}
