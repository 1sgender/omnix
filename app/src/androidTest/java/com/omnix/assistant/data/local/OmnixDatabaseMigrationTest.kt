package com.omnix.assistant.data.local

import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Миграции Room (пункт аудита #7 — HIGH).
 *
 * Валидирует, что экспортированная схема v5 соответствует сущностям и что
 * БД открывается/мигрирует без потери данных. При изменении схемы:
 * 1. добавь MIGRATION_X_Y в OmnixMigrations.ALL;
 * 2. добавь тест runMigrationsAndValidate(TEST_DB, NEW_VERSION, true, MIGRATION_X_Y).
 *
 * Запуск: ./gradlew connectedDebugAndroidTest (требует эмулятора/устройства).
 */
@RunWith(AndroidJUnit4::class)
class OmnixDatabaseMigrationTest {

    @get:Rule
    val helper: MigrationTestHelper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        OmnixDatabase::class.java
    )

    @Test
    fun v5SchemaCreatesAllTablesAndValidates() {
        // Создаём БД из экспортированной схемы 5.json и валидируем её.
        helper.createDatabase(TEST_DB, 5).close()
        helper.runMigrationsAndValidate(TEST_DB, 5, true, *OmnixMigrations.ALL)
    }

    @Test
    fun messagesTableRoundTripsOnV5Schema() {
        val db = helper.createDatabase(TEST_DB, 5)
        db.execSQL(
            "INSERT INTO messages (role, text, timestamp) VALUES ('user', 'тестовое сообщение', 1)"
        )
        db.query("SELECT COUNT(*) FROM messages").use { cursor ->
            cursor.moveToFirst()
            assertTrue("Сообщение должно сохраниться", cursor.getInt(0) >= 1)
        }
        db.close()
    }

    @Test
    fun automationsTableHasTriggerParamColumnOnV5() {
        val db = helper.createDatabase(TEST_DB, 5)
        db.query("SELECT trigger_param FROM automations LIMIT 0").use { cursor ->
            assertTrue("Колонка trigger_param должна существовать", cursor.columnCount >= 1)
        }
        db.close()
    }

    @Test
    fun migration5To6KeepsMessagesInTheEarlierConversation() {
        val v5 = helper.createDatabase(TEST_DB, 5)
        v5.execSQL(
            "INSERT INTO messages (role, text, timestamp) VALUES ('user', 'старое сообщение', 1)"
        )
        v5.close()

        val v6 = helper.runMigrationsAndValidate(TEST_DB, 6, true, OmnixMigrations.MIGRATION_5_6)
        v6.query("SELECT text, conversation_id FROM messages").use { cursor ->
            assertTrue("Сообщение должно пережить миграцию", cursor.moveToFirst())
            assertEquals("старое сообщение", cursor.getString(0))
            assertEquals(0L, cursor.getLong(1))
        }
        v6.close()
    }

    @Test
    fun migration6To7AddsTheRemindersTableAndKeepsMessages() {
        val v6 = helper.createDatabase(TEST_DB, 6)
        v6.execSQL(
            "INSERT INTO messages (role, text, timestamp, conversation_id) VALUES ('user', 'до напоминаний', 1, 0)"
        )
        v6.close()

        val v7 = helper.runMigrationsAndValidate(TEST_DB, 7, true, OmnixMigrations.MIGRATION_6_7)
        v7.execSQL("INSERT INTO reminders (text, trigger_at, status) VALUES ('Позвонить маме', 1, 'PENDING')")
        v7.query("SELECT COUNT(*) FROM reminders").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(1, cursor.getInt(0))
        }
        v7.query("SELECT text FROM messages").use { cursor ->
            assertTrue("Сообщение должно пережить миграцию", cursor.moveToFirst())
            assertEquals("до напоминаний", cursor.getString(0))
        }
        v7.close()
    }

    /**
     * v8 (Memory 2.0): новые таблицы рядом со старыми; прежняя память не
     * трогается — её перенос делает LegacyMemoryMigrator, а откат остаётся возможен.
     */
    @Test
    fun migration7To8AddsMemory2TablesAndKeepsOldMemory() {
        val v7 = helper.createDatabase(TEST_DB, 7)
        v7.execSQL(
            "INSERT INTO memories (type, key_name, content, importance, confidence, access_count, embedding_vector, " +
                "created_at, updated_at, last_accessed_at) VALUES ('FACT', 'user.city', 'Город проживания пользователя: Мары', " +
                "0.9, 0.95, 1, '', 1, 1, 1)"
        )
        v7.execSQL("INSERT INTO facts (fact_key, fact_value, confidence, updated_at) VALUES ('user.city', 'Мары', 1.0, 1)")
        v7.close()

        val v8 = helper.runMigrationsAndValidate(TEST_DB, 8, true, OmnixMigrations.MIGRATION_7_8)
        v8.query("SELECT content FROM memories").use { cursor ->
            assertTrue("Старая память должна пережить миграцию", cursor.moveToFirst())
            assertEquals("Город проживания пользователя: Мары", cursor.getString(0))
        }
        v8.query("SELECT fact_value FROM facts").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("Мары", cursor.getString(0))
        }
        v8.query("SELECT COUNT(*) FROM memory_facts").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(0, cursor.getInt(0))
        }
        v8.close()
    }

    /** Полная цепочка через настоящую Room: схема после миграций совпадает с кодом. */
    @Test
    fun roomOpensV5DatabaseThroughAllMigrations() {
        helper.createDatabase(TEST_DB, 5).close()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = Room.databaseBuilder(context, OmnixDatabase::class.java, TEST_DB)
            .addMigrations(*OmnixMigrations.ALL)
            .build()
        try {
            database.openHelper.writableDatabase
        } finally {
            database.close()
        }
    }

    companion object {
        private const val TEST_DB = "migration-test.db"
    }
}
