package com.omnix.assistant.core.locale

import android.content.Context
import android.content.SharedPreferences
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class OwnAppLocaleTest {

    private fun contextWith(code: String?): Context {
        val prefs = mockk<SharedPreferences> { every { getString(any(), any()) } returns code }
        return mockk { every { getSharedPreferences(any(), any()) } returns prefs }
    }

    @Test
    fun `the chosen language is remembered by its code`() {
        assertEquals(AppLanguage.TK, OwnAppLocale.chosen(contextWith("tk")))
    }

    @Test
    fun `without a choice the phone language stays`() {
        assertNull(OwnAppLocale.chosen(contextWith(null)))
        val phone = contextWith(null)
        assertSame(phone, OwnAppLocale.wrap(phone))
    }
}
