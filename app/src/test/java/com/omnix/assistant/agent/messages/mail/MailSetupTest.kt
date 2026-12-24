package com.omnix.assistant.agent.messages.mail

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MailSetupTest {

    @Test
    fun `where the app password is made`() {
        assertEquals("https://myaccount.google.com/apppasswords", MailSetup.appPasswordUrl("me@gmail.com"))
        assertEquals("https://account.mail.ru/user/2-step-auth/passwords", MailSetup.appPasswordUrl("me@mail.ru"))
        assertEquals("https://id.yandex.ru/security/app-passwords", MailSetup.appPasswordUrl("me@yandex.ru"))
        assertNull(MailSetup.appPasswordUrl("me@company.tm"))
        assertEquals("https://myaccount.google.com/signinoptions/twosv", MailSetup.twoStepUrl("me@gmail.com"))
        assertNull(MailSetup.twoStepUrl("me@mail.ru"))
    }

    @Test
    fun `app password is recognised in the clipboard`() {
        assertEquals("abcdefghijklmnop", MailSetup.appPasswordFromClipboard("abcd efgh ijkl mnop", "me@gmail.com"))
        assertEquals("abcdefghijklmnop", MailSetup.appPasswordFromClipboard(" abcdefghijklmnop\n", "me@gmail.com"))
        assertEquals("aB3dE5gH7jK9mN1pQ2", MailSetup.appPasswordFromClipboard("aB3dE5gH7jK9mN1pQ2", "me@mail.ru"))
    }

    @Test
    fun `other clipboard text is not a password`() {
        listOf(
            "https://myaccount.google.com/apppasswords", "Привет, как дела", "+99365123456", "abcd efgh ijkl",
            "ABCD EFGH IJKL MNOP", "line one\nline two"
        ).forEach { assertNull(it, MailSetup.appPasswordFromClipboard(it, "me@gmail.com")) }
        assertNull(MailSetup.appPasswordFromClipboard("onlylettersword", "me@mail.ru"))
        assertNull(MailSetup.appPasswordFromClipboard(null, "me@gmail.com"))
    }
}
