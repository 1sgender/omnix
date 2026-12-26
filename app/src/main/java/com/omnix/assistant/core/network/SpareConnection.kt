package com.omnix.assistant.core.network

import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient

/**
 * Вопрос по живому соединению, а если ответа долго нет — тот же вопрос по новому.
 *
 * Бесплатный VPN теряет пакеты, а TCP повторяет потерянный всё реже: вопрос шёл до сервера 30 с, хотя
 * сервер отвечает за 0,3–0,6 с (Alcatel, 25.12). Новое соединение проходит сразу. Дальше вопросы идут
 * по тому соединению, которое ответило.
 */
internal class SpareConnection(client: OkHttpClient) {

    private class Lines(val live: OkHttpClient, val spare: OkHttpClient)

    @Volatile
    private var lines = Lines(live = client, spare = client.newBuilder().connectionPool(ConnectionPool()).build())

    /** Кем пойдёт следующий вопрос: соединение открывают заранее у него. */
    val live: OkHttpClient get() = lines.live

    /**
     * @param isFinal ответ получен и ждать второй незачем; обрыв связи и «сервер занят» — не ответ.
     * @param send отправляет вопрос этим клиентом; отмена корутины обрывает запрос.
     */
    suspend fun <T : Any> ask(repeatAfterMs: Long, isFinal: (T) -> Boolean, send: suspend (OkHttpClient) -> T): T = coroutineScope {
        val now = lines
        val first = async { send(now.live) }
        withTimeoutOrNull(repeatAfterMs) { first.await() }?.let { return@coroutineScope it }

        now.spare.connectionPool.evictAll()
        val second = async { send(now.spare) }
        val quick = select<Reply<T>> {
            first.onAwait { Reply(it, first, second) }
            second.onAwait { Reply(it, second, first) }
        }
        val best = if (isFinal(quick.value)) quick else Reply(quick.other.await(), quick.other, quick.from).takeIf { isFinal(it.value) } ?: quick
        best.other.cancel()
        if (best.from === second && isFinal(best.value)) lines = Lines(live = now.spare, spare = now.live)
        best.value
    }

    private class Reply<T>(val value: T, val from: Deferred<T>, val other: Deferred<T>)
}
