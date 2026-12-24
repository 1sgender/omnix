package com.omnix.assistant.agent.messages.mail

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.Charset
import java.util.Base64

class MimeTextTest {

    private fun bytes(text: String, charset: Charset = Charsets.UTF_8) = text.toByteArray(charset)

    @Test
    fun `encoded words in headers`() {
        val b = Base64.getEncoder().encodeToString(bytes("Привет, "))
        val headers = MimeText.headers(
            bytes("Subject: =?UTF-8?B?$b?=\r\n =?utf-8?Q?=D0=BC=D0=B8=D1=80_!?=\r\nFrom: \"Mama\" <MAMA@Example.com>\r\n\r\n")
        )
        // Соседние кодированные слова склеиваются без пробела между ними, «_» в Q — пробел.
        assertEquals("Привет, мир !", headers["subject"])
        assertEquals("Mama", MimeText.senderName(headers.getValue("from")))
        assertEquals("mama@example.com", MimeText.senderAddress(headers.getValue("from")))
    }

    @Test
    fun `sender without display name`() {
        assertEquals("info", MimeText.senderName("info@shop.tm"))
        assertEquals("info", MimeText.senderName("<info@shop.tm>"))
    }

    @Test
    fun `windows-1251 quoted printable`() {
        val qp = bytes("Привет", Charset.forName("windows-1251"))
            .joinToString("") { "=" + (it.toInt() and 0xFF).toString(16).uppercase().padStart(2, '0') }
        val text = MimeText.bodyText("text/plain; charset=windows-1251", "quoted-printable", bytes("$qp =\r\nдруг".replace("друг", "")))
        assertEquals("Привет", text)
    }

    @Test
    fun `koi8-r base64 body`() {
        val body = Base64.getMimeEncoder().encodeToString(bytes("Счёт оплачен", Charset.forName("KOI8-R")))
        assertEquals("Счёт оплачен", MimeText.bodyText("text/plain; charset=\"koi8-r\"", "base64", bytes(body)))
    }

    @Test
    fun `truncated base64 does not crash`() {
        val full = Base64.getEncoder().encodeToString(bytes("Длинное письмо про встречу завтра"))
        val text = MimeText.bodyText("text/plain; charset=utf-8", "base64", bytes(full.take(full.length - 3)))
        assertTrue(text.startsWith("Длинное письмо"))
    }

    @Test
    fun `html only letter`() {
        val html = "<html><head><style>p{color:red}</style><title>t</title></head><body>" +
            "<p>Ваш&nbsp;заказ &laquo;№15&raquo; готов &amp; ждёт</p><br><div>Спасибо&#33;</div><script>x()</script></body></html>"
        assertEquals("Ваш заказ «№15» готов & ждёт\nСпасибо!", MimeText.bodyText("text/html; charset=utf-8", null, bytes(html)))
    }

    @Test
    fun `mixed letter skips attachments and nested alternative prefers plain`() {
        val body = """
            |--outer
            |Content-Type: multipart/alternative; boundary=inner
            |
            |--inner
            |Content-Type: text/html; charset=utf-8
            |
            |<b>HTML</b>
            |--inner
            |Content-Type: text/plain; charset=utf-8
            |
            |Простой текст
            |> цитата прошлого письма
            |--inner--
            |--outer
            |Content-Type: application/pdf; name=a.pdf
            |Content-Disposition: attachment; filename=a.pdf
            |Content-Transfer-Encoding: base64
            |
            |JVBERi0xLjQK
            |--outer--
        """.trimMargin().replace("\n", "\r\n")
        assertEquals("Простой текст", MimeText.bodyText("multipart/mixed; boundary=\"outer\"", null, bytes(body)))
    }

    @Test
    fun `attachment only letter has no text`() {
        val body = "--x\r\nContent-Type: image/png\r\nContent-Transfer-Encoding: base64\r\n\r\niVBORw0KGgo=\r\n--x--\r\n"
        assertEquals("", MimeText.bodyText("multipart/mixed; boundary=x", null, bytes(body)))
    }

    @Test
    fun `missing content type is plain text`() {
        assertEquals("hello world", MimeText.bodyText(null, null, bytes("hello\r\n\r\n   world")).replace("\n", " "))
    }

    @Test
    fun `speech drops links`() {
        val message = MailMessage(
            key = "k", uid = 1, sender = "Ахмед", address = "a@b.c", subject = "Встреча",
            text = "Ссылка https://example.com/very/long?x=1 завтра", dateMs = 0, seen = false
        )
        val spoken = MailSpeech.describe(listOf(message), newOnly = true)
        assertFalse(spoken.contains("http"))
        assertEquals("Новое письмо. От Ахмед: «Встреча». Ссылка завтра.", spoken)
    }

    @Test
    fun `speech counts letters`() {
        val list = (1..3).map {
            MailMessage("k$it", it.toLong(), "S$it", "s$it@x.y", "Тема $it", "", it.toLong(), false)
        }
        assertEquals(
            "3 новых письма.\nОт S1: «Тема 1».\nОт S2: «Тема 2».\nОт S3: «Тема 3».",
            MailSpeech.describe(list, newOnly = true)
        )
        assertTrue(MailSpeech.describe(list, newOnly = false).startsWith("Последние 3 письма."))
        assertTrue(MailSpeech.describe(list, newOnly = true, important = true).startsWith("3 новых важных письма."))
    }

    /** 23.12: «Превышен лимит устройств» прочиталось трижды подряд, а в другом письме — ряд «=====». */
    @Test
    fun `the same letter is read once and rulers are not read`() {
        fun mail(uid: Long, sender: String, subject: String, text: String) =
            MailMessage("k$uid", uid, sender, "a@b.c", subject, text, uid, false)
        val list = listOf(
            mail(1, "Happ", "Превышен лимит", "первое"),
            mail(2, "Happ", "Превышен лимит", "второе"),
            mail(3, "Microsoft", "Copilot", "Новый вид ======= Мы перешли")
        )
        assertEquals(
            "3 новых письма.\nОт Happ, 2 письма: «Превышен лимит». второе.\nОт Microsoft: «Copilot». Новый вид Мы перешли.",
            MailSpeech.describe(list, newOnly = true)
        )
    }
}
