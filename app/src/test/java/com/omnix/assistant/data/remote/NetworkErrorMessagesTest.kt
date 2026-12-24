package com.omnix.assistant.data.remote

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException

/**
 * Контракт [NetworkErrorMessages]: каждый класс сетевого сбоя даёт
 * СВОЮ понятную причину — пользователь по сообщению отличает «нет
 * интернета» от «сервер молчит» и «сеть обрывает соединение».
 */
class NetworkErrorMessagesTest {

    @Test
    fun `read timeout says the server is slow`() {
        val msg = NetworkErrorMessages.messageFor(SocketTimeoutException("read timed out"))
        assertTrue("expected timeout reason in: '$msg'", msg.contains("долго не отвечает"))
    }

    @Test
    fun `call timeout of OkHttp is a timeout too, not a class name`() {
        val msg = NetworkErrorMessages.messageFor(InterruptedIOException("timeout"))
        assertTrue("expected timeout reason in: '$msg'", msg.contains("долго не отвечает"))
        assertFalse("class name leaked into: '$msg'", msg.contains("Exception"))
    }

    @Test
    fun `unknown host names the blocked network and the way out`() {
        val msg = NetworkErrorMessages.messageFor(
            UnknownHostException("omnix.144.31.14.236.sslip.io")
        )
        assertTrue("expected reason in: '$msg'", msg.contains("нет интернета"))
        assertTrue("expected advice in: '$msg'", msg.contains("VPN"))
    }

    @Test
    fun `connection refused maps to no-connection reason`() {
        val msg = NetworkErrorMessages.messageFor(ConnectException("Connection refused"))
        assertTrue("expected no-connection reason in: '$msg'", msg.contains("нет соединения"))
    }

    @Test
    fun `ssl failure maps to its own reason`() {
        val msg = NetworkErrorMessages.messageFor(
            SSLHandshakeException("certificate mismatch")
        )
        assertTrue("expected SSL reason in: '$msg'", msg.contains("защищённое соединение"))
    }

    @Test
    fun `any other failure stays readable`() {
        val msg = NetworkErrorMessages.messageFor(IOException("boom"))
        assertTrue("expected advice in: '$msg'", msg.contains("ещё раз"))
        assertFalse("class name leaked into: '$msg'", msg.contains("Exception"))
    }

    @Test
    fun `lost connections count as unreachable, a server answer does not`() {
        assertTrue(NetworkErrorMessages.isUnreachable(InterruptedIOException("timeout")))
        assertTrue(NetworkErrorMessages.isUnreachable(SocketException("Connection reset")))
        assertTrue(NetworkErrorMessages.isUnreachable(ConnectException("refused")))
        assertFalse(NetworkErrorMessages.isUnreachable(IOException("Canceled")))
    }

    @Test
    fun `every message carries the server prefix for consistency`() {
        val msg = NetworkErrorMessages.messageFor(IOException("x"))
        assertTrue(
            "expected stable prefix in: '$msg'",
            msg.startsWith("Не получилось связаться с OMNIX:")
        )
    }
}
