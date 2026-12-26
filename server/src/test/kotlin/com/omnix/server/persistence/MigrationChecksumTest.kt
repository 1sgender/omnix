package com.omnix.server.persistence

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MigrationChecksumTest {

    private val unix = "CREATE TABLE a (\n    id INTEGER\n);\n"
    private val windows = unix.replace("\n", "\r\n")

    @Test
    fun `line endings do not change the checksum`() {
        assertEquals(MigrationChecksum.of(unix), MigrationChecksum.of(windows))
        assertTrue(MigrationChecksum.matches(MigrationChecksum.of(unix), windows))
    }

    /** На рабочей базе V15 записана 23.12 суммой файла с CRLF. */
    @Test
    fun `migration recorded from a Windows build is accepted`() {
        val recorded = "96ce20c60326cf3ca3700fb5a7493c8e076021f5965195dc4529f1761a663e37"
        val sql = checkNotNull(javaClass.getResourceAsStream("/db/migration/V015__deletion_requests.sql"))
            .use { String(it.readBytes(), Charsets.UTF_8) }

        assertTrue(MigrationChecksum.matches(recorded, sql))
    }

    @Test
    fun `edited migration is still refused`() {
        val recorded = MigrationChecksum.of(unix)

        assertFalse(MigrationChecksum.matches(recorded, unix.replace("INTEGER", "BIGINT")))
        assertFalse(MigrationChecksum.matches(recorded, "$unix\n"))
        assertFalse(MigrationChecksum.matches("", unix))
    }
}
