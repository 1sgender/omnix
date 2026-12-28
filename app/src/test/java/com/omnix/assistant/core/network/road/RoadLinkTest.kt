package com.omnix.assistant.core.network.road

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Base64

class RoadLinkTest {

    private val reality = "vless://id@one.example:443?type=xhttp&security=reality&pbk=k"
    private val tls = "vless://id@two.example:443?security=tls&type=grpc"
    private val open = "vless://id@three.example:80?security=none"

    @Test
    fun `a subscription is found inside pasted text`() {
        val link = RoadLink.parse("  вот ссылка: https://vpn.example/sub/abc  ") as RoadLink.Subscription
        assertEquals("https://vpn.example/sub/abc", link.url)
    }

    @Test
    fun `servers can be pasted instead of a subscription`() {
        val link = RoadLink.parse("$reality#Имя\n$tls") as RoadLink.Servers
        assertEquals(listOf(reality, tls), link.links)
    }

    @Test
    fun `something else is not a link`() {
        listOf("", "   ", "привет", "http://vpn.example/sub", "vless://", open).forEach {
            assertNull(it, RoadLink.parse(it))
        }
    }

    @Test
    fun `a list is read as text and as base64`() {
        val body = "#profile-title: x\n$reality#Один\r\n$tls#Два\n$reality#Повтор\n$open\nss://other\n"
        val expected = listOf(reality, tls)
        assertEquals(expected, RoadLink.servers(body))
        assertEquals(expected, RoadLink.servers(Base64.getEncoder().encodeToString(body.toByteArray())))
        assertEquals(expected, RoadLink.servers(Base64.getUrlEncoder().withoutPadding().encodeToString(body.toByteArray())))
    }

    @Test
    fun `a page instead of a list gives no servers`() {
        assertEquals(emptyList<String>(), RoadLink.servers("<html><body>Not found</body></html>"))
    }

    @Test
    fun `a huge list is cut`() {
        val body = (1..100).joinToString("\n") { "vless://id@s$it.example:443?security=tls" }
        assertEquals(32, RoadLink.servers(body).size)
    }
}
