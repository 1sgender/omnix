package com.omnix.assistant.data.remote

import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/**
 * Конкретные причины сетевых сбоев для сообщений пользователю.
 *
 * По безликому «Ошибка сети» невозможно отличить выключенный интернет от
 * блокировки сервера оператором связи. [OmnixApiClient] включает причину из
 * этого маппера в сообщение, которое попадает и в чат, и в голосовую озвучку,
 * поэтому в ней нет названий классов и терминов: они остаются в журнале.
 *
 * Чистый объект без Android-зависимостей — покрывается JVM-тестами.
 */
object NetworkErrorMessages {

    /** Короткая человекочитаемая причина сбоя по типу исключения. */
    fun reasonFor(e: IOException): String = when (kindOf(e)) {
        Kind.TIMEOUT -> "сервер долго не отвечает"
        Kind.NO_HOST -> "нет интернета или эта сеть не пускает к серверу — проверьте связь или включите VPN"
        Kind.NO_CONNECTION -> "нет соединения с сервером — проверьте интернет или включите VPN"
        Kind.SECURITY -> "сеть обрывает защищённое соединение — попробуйте другую сеть или VPN"
        Kind.INTERRUPTED -> "связь прервалась на полпути — попробуйте ещё раз"
    }

    enum class Kind { TIMEOUT, NO_HOST, NO_CONNECTION, SECURITY, INTERRUPTED }

    /**
     * Вид сбоя. Общий таймаут вызова OkHttp приходит как [InterruptedIOException],
     * а не [java.net.SocketTimeoutException] (его наследник): раньше пользователь
     * видел «сетевая ошибка (InterruptedIOException)» (скриншот владельца 22.12).
     */
    fun kindOf(e: IOException): Kind = when (e) {
        is InterruptedIOException -> Kind.TIMEOUT
        is UnknownHostException -> Kind.NO_HOST
        is ConnectException, is NoRouteToHostException -> Kind.NO_CONNECTION
        is SSLException -> Kind.SECURITY
        else -> Kind.INTERRUPTED
    }

    /** Ответа сервера не было вовсе: запрос можно отдать модели на телефоне или повторить. */
    fun isUnreachable(e: Throwable): Boolean =
        e is SocketException || e is UnknownHostException || e is InterruptedIOException ||
            e is SSLException || e is EOFException || e.cause is EOFException

    /** Соединение было и оборвалось (не «сервер молчит» и не «адрес закрыт»): повтор обычно помогает. */
    fun isDropped(e: Throwable): Boolean = when (e) {
        is ConnectException, is NoRouteToHostException, is UnknownHostException, is InterruptedIOException -> false
        else -> isUnreachable(e)
    }

    /** Полное сообщение об ошибке для показа пользователю. */
    fun messageFor(e: IOException): String =
        "Не получилось связаться с OMNIX: ${reasonFor(e)}."
}
