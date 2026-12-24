package com.omnix.server

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** Миграции перечислены в DatabaseMigrator вручную: забытый там файл молча не применится. */
class DatabaseMigrationsIntegrationTest : PostgresTestSupport() {

    @Test
    fun `every migration file is applied`() {
        val folder = File(checkNotNull(javaClass.getResource("/db/migration")).toURI())
        val files = folder.listFiles().orEmpty()
            .mapNotNull { Regex("""V(\d+)__\w+\.sql""").matchEntire(it.name)?.groupValues?.get(1)?.toInt() }
            .sorted()
        val applied = dataSource.connection.use { connection ->
            connection.createStatement().use { statement ->
                statement.executeQuery("SELECT version FROM schema_migrations ORDER BY version").use { rows ->
                    buildList { while (rows.next()) add(rows.getInt(1)) }
                }
            }
        }
        assertEquals(files, applied)
    }
}
