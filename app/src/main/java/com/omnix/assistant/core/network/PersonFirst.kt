package com.omnix.assistant.core.network

import okhttp3.Interceptor
import okhttp3.Response
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Вопрос человека важнее фоновой загрузки: пока он в сети, файлы моделей не качаются.
 *
 * Alcatel 3L на бесплатном VPN, 23.12: две загрузки занимали весь канал, и погода не успевала прийти
 * за 12 с. Без них она пришла сразу.
 */
class PersonFirst(private val nanoTime: () -> Long = System::nanoTime) : Interceptor {

    private val asking = AtomicInteger(0)

    @Volatile
    private var lastAnswerAt = nanoTime() - GRACE_NANOS

    /** Ещё немного после ответа: он дочитывается, а за первым запросом часто идёт второй. */
    val isWaiting: Boolean get() = asking.get() > 0 || nanoTime() - lastAnswerAt < GRACE_NANOS

    override fun intercept(chain: Interceptor.Chain): Response {
        asking.incrementAndGet()
        try {
            return chain.proceed(chain.request())
        } finally {
            lastAnswerAt = nanoTime()
            asking.decrementAndGet()
        }
    }

    companion object {
        private val GRACE_NANOS = TimeUnit.SECONDS.toNanos(2)

        /** Общий на приложение: стоит на клиенте, которым ходят вопросы, и его слушают загрузки. */
        val shared = PersonFirst()
    }
}
