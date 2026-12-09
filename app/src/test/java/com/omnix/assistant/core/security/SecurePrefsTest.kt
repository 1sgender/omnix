package com.omnix.assistant.core.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.fail
import org.junit.Test
import java.security.KeyStoreException

class SecurePrefsTest {

    @Test
    fun `healthy store opens once without reset`() {
        var opens = 0
        var resets = 0
        val result = openOrReset(
            open = { opens++; "prefs" },
            reset = { resets++ },
            onFailure = { fail("no failure expected") }
        )
        assertEquals("prefs", result)
        assertEquals(1, opens)
        assertEquals(0, resets)
    }

    @Test
    fun `damaged store is reported, reset and reopened`() {
        val damage = KeyStoreException("bad tag")
        var opens = 0
        var resets = 0
        var reported: Exception? = null
        val result = openOrReset(
            open = {
                opens++
                if (resets == 0) throw damage
                "fresh"
            },
            reset = { resets++ },
            onFailure = { reported = it }
        )
        assertEquals("fresh", result)
        assertEquals(2, opens)
        assertEquals(1, resets)
        assertSame(damage, reported)
    }

    @Test
    fun `second failure after reset is not swallowed`() {
        var resets = 0
        try {
            openOrReset<String>(
                open = { throw IllegalStateException("still broken") },
                reset = { resets++ },
                onFailure = {}
            )
            fail("expected the second failure to propagate")
        } catch (e: IllegalStateException) {
            assertEquals("still broken", e.message)
        }
        assertEquals(1, resets)
    }
}
