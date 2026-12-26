package com.omnix.assistant.voice.audio

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Очередь переключений звука (наушник, динамик, обычный режим) в одном своём потоке.
 *
 * Android перестраивает звук до секунды и всё это время держит вызвавший поток. Пока
 * переключали из потока экрана, нажатие на логотип замораживало приложение на 1,2 с
 * (S24, 26.12: 140 пропущенных кадров).
 *
 *  - Поток экрана никогда не ждёт: просьба встаёт в очередь.
 *  - Фоновый поток ждёт переключения, как раньше: дальше он открывает микрофон.
 *  - Важна последняя просьба: те, что не успели начаться, пропускаются.
 *  - Просьба из самого потока звука выполняется сразу и чужих не отменяет.
 */
internal class AudioRouteQueue(
    /** Поставить в очередь; false — поток звука уже остановлен. */
    private val post: (() -> Unit) -> Boolean,
    private val onQueueThread: () -> Boolean,
    private val onMainThread: () -> Boolean,
    private val waitMs: Long = WAIT_MS
) {
    private val latest = AtomicLong()

    fun switch(change: () -> Unit) {
        if (onQueueThread()) {
            change()
            return
        }
        val ticket = latest.incrementAndGet()
        val done = CountDownLatch(1)
        val posted = post {
            try {
                if (ticket == latest.get()) change()
            } finally {
                done.countDown()
            }
        }
        if (posted && !onMainThread()) done.await(waitMs, TimeUnit.MILLISECONDS)
    }

    private companion object {
        /** Дольше переключение не длится; зависший звук не должен держать и фоновую работу. */
        const val WAIT_MS = 2_500L
    }
}
