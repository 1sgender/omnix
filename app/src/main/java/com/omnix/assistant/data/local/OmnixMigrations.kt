package com.omnix.assistant.data.local

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Supported Room migrations from the first release-candidate schema onward.
 *
 * Only v5 has an authentic exported schema in this repository. Schemas v1-v4
 * cannot be reconstructed safely without Git history/released artifacts, so
 * guessed migrations are forbidden. [LegacyDatabasePolicy] implements the
 * declared breaking-change strategy: archive an unsupported legacy DB inside
 * app-private storage, record the event, then create a clean v5 database.
 *
 * For every future schema change:
 * 1. update entities and increment [OmnixDatabase] version;
 * 2. add `MIGRATION_X_Y` below;
 * 3. export and commit both schema JSON files;
 * 4. add a MigrationTestHelper step and full-chain test;
 * 5. never add a broad destructive fallback.
 */
object OmnixMigrations {
    /** Earliest schema from which in-place upgrades are supported. */
    const val MIN_SUPPORTED_VERSION = 5

    /** The schema [OmnixDatabase] declares; bump it together with a migration. */
    const val CURRENT_VERSION = 8

    /**
     * v6: the chat is split into conversations (owner, 2026-10-21: every
     * launch starts a new chat, past ones stay in history). Existing
     * messages keep every row and land in conversation 0, shown as one
     * earlier conversation.
     */
    val MIGRATION_5_6: Migration = object : Migration(5, 6) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "ALTER TABLE `messages` ADD COLUMN `conversation_id` INTEGER NOT NULL DEFAULT 0"
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_messages_conversation_id` " +
                    "ON `messages` (`conversation_id`)"
            )
        }
    }

    /**
     * v7: reminders («напомни в 18:00 позвонить маме»). Новая таблица, старые
     * данные не затрагиваются.
     */
    val MIGRATION_6_7: Migration = object : Migration(6, 7) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `reminders` (" +
                    "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`text` TEXT NOT NULL, " +
                    "`trigger_at` INTEGER NOT NULL, " +
                    "`status` TEXT NOT NULL)"
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_reminders_status_trigger_at` " +
                    "ON `reminders` (`status`, `trigger_at`)"
            )
        }
    }

    /**
     * v8: OMNIX Memory 2.0 — факты с историей, связи, векторы. Только новые
     * таблицы: старые memories/facts/preferences/procedures не меняются и
     * остаются источником для переноса ([com.omnix.assistant.agent.memory.v2.store.LegacyMemoryMigrator])
     * и для отката.
     */
    val MIGRATION_7_8: Migration = object : Migration(7, 8) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `memory_facts` (" +
                    "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`subject_key` TEXT NOT NULL, `subject_enc` TEXT NOT NULL, `predicate` TEXT NOT NULL, " +
                    "`object_key` TEXT NOT NULL, `object_enc` TEXT NOT NULL, `text_enc` TEXT NOT NULL, " +
                    "`category` TEXT NOT NULL, `confidence` REAL NOT NULL, `importance` REAL NOT NULL, " +
                    "`source` TEXT NOT NULL, `language` TEXT NOT NULL, `sensitivity` TEXT NOT NULL, `status` TEXT NOT NULL, " +
                    "`created_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, `valid_from` INTEGER, `valid_until` INTEGER, " +
                    "`legacy_id` INTEGER, `access_count` INTEGER NOT NULL, `last_accessed_at` INTEGER NOT NULL, " +
                    "`key_version` INTEGER NOT NULL)"
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_memory_facts_subject_key_predicate_status` " +
                    "ON `memory_facts` (`subject_key`, `predicate`, `status`)"
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_memory_facts_status` ON `memory_facts` (`status`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_memory_facts_object_key` ON `memory_facts` (`object_key`)")
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_memory_facts_legacy_id` ON `memory_facts` (`legacy_id`)")
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `memory_relations` (" +
                    "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `from_id` INTEGER NOT NULL, `to_id` INTEGER NOT NULL, " +
                    "`type` TEXT NOT NULL, `created_at` INTEGER NOT NULL)"
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_memory_relations_from_id` ON `memory_relations` (`from_id`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_memory_relations_to_id` ON `memory_relations` (`to_id`)")
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `index_memory_relations_from_id_to_id_type` " +
                    "ON `memory_relations` (`from_id`, `to_id`, `type`)"
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `memory_embeddings` (" +
                    "`fact_id` INTEGER NOT NULL, `model_id` TEXT NOT NULL, `dim` INTEGER NOT NULL, " +
                    "`vector_enc` BLOB NOT NULL, `text_hash` TEXT NOT NULL, `updated_at` INTEGER NOT NULL, " +
                    "PRIMARY KEY(`fact_id`))"
            )
        }
    }

    /** Supported migrations in ascending order. */
    val ALL: Array<Migration> = arrayOf(MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8)
}
