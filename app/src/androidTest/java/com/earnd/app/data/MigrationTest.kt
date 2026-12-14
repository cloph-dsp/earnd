package com.earnd.app.data

import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The 13 -> 16 chain, executed for real on a device: every hop, the full chain, and a Room open.
 *
 * These are the tests that would catch a schema drift between the migrations and the exported JSONs,
 * which is exactly what a fresh install never exercises and an upgrade crashes on.
 */
@RunWith(AndroidJUnit4::class)
class MigrationTest {

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        EarndDatabase::class.java,
    )

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext

    // ---- hop 13 -> 14: a session knows how much of it the bank advanced ----

    @Test
    fun migrate13To14_keepsRowsAndDefaultsBorrowedMinutes() {
        helper.createDatabase(DB, 13).use { db ->
            db.execSQL("INSERT INTO setting (`key`, value) VALUES ('smoke', '1')")
            db.execSQL("INSERT INTO unlock_session (startedAt, plannedEndAt, reason) VALUES (10, 20, 'r')")
        }

        helper.runMigrationsAndValidate(DB, 14, true, EarndDatabase.MIGRATION_13_14).use { db ->
            assertEquals(1, db.count("SELECT COUNT(*) FROM setting WHERE `key` = 'smoke'"))
            assertEquals(1, db.count("SELECT COUNT(*) FROM unlock_session"))

            val column = db.columns("unlock_session").getValue("borrowedMinutes")
            assertEquals("INTEGER", column.type)
            assertTrue("borrowedMinutes must be NOT NULL", column.notNull)
            assertEquals("0", column.default)

            // A fresh insert that omits the column takes the default; the old row was backfilled by it too.
            db.execSQL("INSERT INTO unlock_session (startedAt, plannedEndAt, reason) VALUES (30, 40, 'r')")
            assertEquals(0, db.count("SELECT borrowedMinutes FROM unlock_session WHERE startedAt = 30"))
            assertEquals(0, db.count("SELECT MIN(borrowedMinutes) FROM unlock_session"))
        }
    }

    // ---- hop 14 -> 15: a reminder can count from the day's start ----

    @Test
    fun migrate14To15_addsNullableWakeOffsetMin() {
        helper.createDatabase(DB, 14).use { db ->
            db.execSQL("INSERT INTO setting (`key`, value) VALUES ('smoke', '1')")
            db.execSQL("INSERT INTO unlock_session (startedAt, plannedEndAt, reason, borrowedMinutes) VALUES (10, 20, 'r', 7)")
            db.execSQL(
                "INSERT INTO alarm_config (ownerKind, ownerId, atDue, offsetsBeforeMin, style, nagMode, nagEveryMin, vibrate, snoozeMaxCount) " +
                    "VALUES ('HABIT', 1, 0, '[]', 'RING', 'OFF', 0, 1, 0)",
            )
        }

        helper.runMigrationsAndValidate(DB, 15, true, EarndDatabase.MIGRATION_14_15).use { db ->
            assertEquals(1, db.count("SELECT COUNT(*) FROM setting WHERE `key` = 'smoke'"))
            assertEquals(7, db.count("SELECT borrowedMinutes FROM unlock_session WHERE startedAt = 10"))

            val column = db.columns("alarm_config").getValue("wakeOffsetMin")
            assertEquals("INTEGER", column.type)
            assertTrue("wakeOffsetMin must be nullable", !column.notNull)
            assertEquals(null, column.default)
            // The row that predates the column keeps a null offset: no clock reminder, counted from day start.
            assertEquals(1, db.count("SELECT COUNT(*) FROM alarm_config WHERE wakeOffsetMin IS NULL"))
        }
    }

    // ---- hop 15 -> 16: the ledger's two hot-path indices ----

    @Test
    fun migrate15To16_createsBothLedgerIndices() {
        helper.createDatabase(DB, 15).use { db ->
            db.execSQL("INSERT INTO setting (`key`, value) VALUES ('smoke', '1')")
            db.execSQL("INSERT INTO ledger (at, kind, minutes, periodKey, remaining) VALUES (1, 'EARN', 5, 2, 5)")
        }

        helper.runMigrationsAndValidate(DB, 16, true, EarndDatabase.MIGRATION_15_16).use { db ->
            assertEquals(5, db.count("SELECT minutes FROM ledger WHERE `at` = 1"))

            val actual = db.indices("ledger")
            val expected = expectedLedgerIndicesFromSchema(16)
            assertEquals("ledger indices disagree with 16.json", expected, actual)
        }
    }

    // ---- the whole chain, as one upgrader would run it ----

    @Test
    fun fullChain13To16_keepsEveryRowAndEveryArtifact() {
        helper.createDatabase(DB, 13).use { db ->
            db.execSQL("INSERT INTO setting (`key`, value) VALUES ('smoke', '1')")
            db.execSQL("INSERT INTO unlock_session (startedAt, plannedEndAt, reason) VALUES (10, 20, 'r')")
            db.execSQL("INSERT INTO ledger (at, kind, minutes, periodKey, remaining) VALUES (1, 'EARN', 5, 2, 5)")
        }

        helper.runMigrationsAndValidate(
            DB, 16, true,
            EarndDatabase.MIGRATION_13_14,
            EarndDatabase.MIGRATION_14_15,
            EarndDatabase.MIGRATION_15_16,
        ).use { db ->
            assertEquals(1, db.count("SELECT COUNT(*) FROM setting WHERE `key` = 'smoke'"))
            assertEquals(1, db.count("SELECT COUNT(*) FROM unlock_session"))
            assertEquals(5, db.count("SELECT minutes FROM ledger WHERE `at` = 1"))

            assertEquals("0", db.columns("unlock_session").getValue("borrowedMinutes").default)
            assertTrue(!db.columns("alarm_config").getValue("wakeOffsetMin").notNull)
            assertEquals(expectedLedgerIndicesFromSchema(16), db.indices("ledger"))
        }
    }

    /**
     * The one that crash-loops a real upgrader if the chain is wrong: the 13 database is opened by
     * EarndDatabase itself, Room runs 13 -> 16 and validates the result against the compiled schema.
     */
    @Test
    fun roomOpensA13DatabaseThroughTheRealBuilder() {
        helper.createDatabase(DB, 13).use { db ->
            db.execSQL("INSERT INTO setting (`key`, value) VALUES ('smoke', '1')")
            db.execSQL("INSERT INTO unlock_session (startedAt, plannedEndAt, reason) VALUES (10, 20, 'r')")
            db.execSQL("INSERT INTO ledger (at, kind, minutes, periodKey, remaining) VALUES (1, 'EARN', 5, 2, 5)")
        }

        val room = Room.databaseBuilder(context, EarndDatabase::class.java, DB)
            .addMigrations(*ALL_MIGRATIONS)
            .allowMainThreadQueries()
            .build()
        try {
            // Opening is the assertion: a mismatch throws instead of handing back a database.
            val raw = room.openHelper.writableDatabase
            assertEquals(1, raw.count("SELECT COUNT(*) FROM setting WHERE `key` = 'smoke'"))
            assertEquals(5, raw.count("SELECT minutes FROM ledger WHERE `at` = 1"))
            assertEquals(0, raw.count("SELECT borrowedMinutes FROM unlock_session WHERE startedAt = 10"))

            // The DAO layer agrees the upgrade produced a working database.
            assertEquals("1", runBlocking { room.settingDao().get("smoke") })
        } finally {
            room.close()
        }
    }

    /**
     * Proof the harness fails when it should: the same 14 -> 15 hop with no migration supplied must throw
     * instead of silently passing. Not a schema test; a test of the test.
     */
    @Test
    fun emptyMigrationListIsRejected() {
        helper.createDatabase(DB, 14).close()
        assertThrows(IllegalStateException::class.java) {
            helper.runMigrationsAndValidate(DB, 15, true)
        }
    }

    // ---- helpers ----

    private data class Column(val type: String, val notNull: Boolean, val default: String?)

    private fun SupportSQLiteDatabase.columns(table: String): Map<String, Column> =
        query("PRAGMA table_info(`$table`)").use { c ->
            buildMap {
                while (c.moveToNext()) {
                    val default = if (c.isNull(4)) null else c.getString(4)
                    put(c.getString(1), Column(c.getString(2), c.getInt(3) != 0, default))
                }
            }
        }

    private fun SupportSQLiteDatabase.indices(table: String): Set<String> =
        query("SELECT name FROM sqlite_master WHERE type = 'index' AND tbl_name = ?", arrayOf<Any>(table)).use { c ->
            buildSet { while (c.moveToNext()) add(c.getString(0)) }
        }

    private fun SupportSQLiteDatabase.count(sql: String): Int =
        query(sql).use { c -> if (c.moveToFirst()) c.getInt(0) else -1 }

    /** The indices the compiled schema (and so 16.json) expects on ledger, read from the exported JSON itself. */
    private fun expectedLedgerIndicesFromSchema(version: Int): Set<String> {
        val json = instrumentation.context.assets
            .open("com.earnd.app.data.EarndDatabase/$version.json")
            .bufferedReader().use { it.readText() }
        val entities = JSONObject(json).getJSONObject("database").getJSONArray("entities")
        for (i in 0 until entities.length()) {
            val entity = entities.getJSONObject(i)
            if (entity.getString("tableName") != "ledger") continue
            val indices = entity.getJSONArray("indices")
            return buildSet { for (j in 0 until indices.length()) add(indices.getJSONObject(j).getString("name")) }
        }
        error("ledger missing from $version.json")
    }

    private companion object {
        const val DB = "earnd-migration-test.db"

        val ALL_MIGRATIONS = arrayOf(
            EarndDatabase.MIGRATION_1_2, EarndDatabase.MIGRATION_2_3, EarndDatabase.MIGRATION_3_4,
            EarndDatabase.MIGRATION_4_5, EarndDatabase.MIGRATION_5_6, EarndDatabase.MIGRATION_6_7,
            EarndDatabase.MIGRATION_7_8, EarndDatabase.MIGRATION_8_9, EarndDatabase.MIGRATION_9_10,
            EarndDatabase.MIGRATION_10_11, EarndDatabase.MIGRATION_11_12, EarndDatabase.MIGRATION_12_13,
            EarndDatabase.MIGRATION_13_14, EarndDatabase.MIGRATION_14_15, EarndDatabase.MIGRATION_15_16,
        )
    }
}
