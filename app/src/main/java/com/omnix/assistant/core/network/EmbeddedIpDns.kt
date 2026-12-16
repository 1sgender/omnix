package com.omnix.assistant.core.network

import okhttp3.Dns
import java.net.InetAddress

/**
 * Адрес сервера OMNIX без DNS: имя вида `omnix.144.31.14.236.sslip.io` уже
 * содержит IP. Домашние роутеры в Туркменистане отвечают на это имя
 * `127.0.0.1` (замечено 15.12.2026), и многие VPN не перехватывают DNS —
 * приложение стучалось «в никуда» даже с включённым VPN и не могло проверить
 * лицензию. IP берётся из самого имени; TLS по-прежнему проверяет сертификат
 * на это имя. Остальные адреса — обычный системный DNS.
 */
object EmbeddedIpDns : Dns {

    private val EMBEDDED = Regex(
        "(?:^|[.-])(\\d{1,3})[.-](\\d{1,3})[.-](\\d{1,3})[.-](\\d{1,3})\\.(?:sslip\\.io|nip\\.io)\\.?$",
        RegexOption.IGNORE_CASE
    )

    /** IPv4 из имени sslip.io / nip.io или null. */
    fun embeddedAddress(host: String): ByteArray? {
        val m = EMBEDDED.find(host) ?: return null
        val octets = m.groupValues.drop(1).map { it.toInt() }
        if (octets.any { it > MAX_OCTET }) return null
        return ByteArray(octets.size) { octets[it].toByte() }
    }

    override fun lookup(hostname: String): List<InetAddress> {
        embeddedAddress(hostname)?.let { return listOf(InetAddress.getByAddress(hostname, it)) }
        return Dns.SYSTEM.lookup(hostname)
    }

    private const val MAX_OCTET = 255
}
