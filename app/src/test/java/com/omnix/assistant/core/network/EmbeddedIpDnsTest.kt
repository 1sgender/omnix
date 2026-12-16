package com.omnix.assistant.core.network

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EmbeddedIpDnsTest {

    private fun ip(vararg octets: Int) = ByteArray(octets.size) { octets[it].toByte() }

    @Test
    fun `server address comes from the name, not from the router`() {
        assertArrayEquals(ip(144, 31, 14, 236), EmbeddedIpDns.embeddedAddress("omnix.144.31.14.236.sslip.io"))
        assertArrayEquals(ip(144, 31, 14, 236), EmbeddedIpDns.embeddedAddress("OMNIX.144-31-14-236.SSLIP.IO"))
        assertArrayEquals(ip(10, 0, 0, 1), EmbeddedIpDns.embeddedAddress("10.0.0.1.nip.io"))
        val resolved = EmbeddedIpDns.lookup("omnix.144.31.14.236.sslip.io").single()
        assertArrayEquals(ip(144, 31, 14, 236), resolved.address)
        // Имя хоста сохраняется: TLS проверяет сертификат на него, а не на IP.
        assertEquals("omnix.144.31.14.236.sslip.io", resolved.hostName)
    }

    @Test
    fun `other names are left to system dns`() {
        assertNull(EmbeddedIpDns.embeddedAddress("api.github.com"))
        assertNull(EmbeddedIpDns.embeddedAddress("omnix.300.1.1.1.sslip.io"))
        assertNull(EmbeddedIpDns.embeddedAddress("144.31.14.236.example.com"))
    }
}
