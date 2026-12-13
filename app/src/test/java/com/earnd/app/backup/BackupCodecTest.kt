package com.earnd.app.backup

import com.earnd.app.i18n.TestStr
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class BackupCodecTest {
    @Before fun english() = TestStr.install()
    @After fun uninstallStrings() = TestStr.uninstall()

    private val sample = BackupData(
        schemaVersion = 7,
        exportedAt = 1_790_000_000_000L,
        tables = mapOf(
            "habit" to listOf(
                linkedMapOf("id" to 1L, "name" to "Read \"20\" pages\nslowly ção ☕", "targetQuantity" to 2.5, "unit" to null),
                linkedMapOf("id" to 2L, "name" to "Walk", "targetQuantity" to null, "unit" to "km"),
            ),
            "setting" to listOf(linkedMapOf("key" to "s.hardMode", "value" to "true")),
            "ledger_entry" to emptyList(),
        ),
    )
    private val columns = mapOf(
        "habit" to setOf("id", "name", "targetQuantity", "unit"),
        "setting" to setOf("key", "value"),
        "ledger_entry" to setOf("id", "minutes"),
    )

    @Test fun roundTripPreservesEverything() {
        val back = BackupCodec.decode(BackupCodec.encode(sample))
        assertEquals(sample, back)
        assertEquals(3, back.rowCount())
        assertNull(BackupCodec.validate(back, 7, columns))
    }

    @Test fun rejectsForeignOrBrokenFiles() {
        listOf("", "{", "[]", """{"format":"other"}""", """{"format":"earnd-backup","formatVersion":99,"schemaVersion":1,"tables":{}}""")
            .forEach { text ->
                try { BackupCodec.decode(text); fail("accepted: $text") } catch (_: BackupFormatException) {}
            }
    }

    @Test fun validateFlagsSchemaMismatch() {
        assertTrue(BackupCodec.validate(sample, 1, columns)!!.contains("newer"))
        assertTrue(BackupCodec.validate(sample, 7, columns - "setting")!!.contains("setting"))
        val extra = sample.copy(tables = mapOf("setting" to listOf(mapOf("key" to "a", "bogus" to 1L))))
        assertTrue(BackupCodec.validate(extra, 7, columns)!!.contains("bogus"))
    }

    @Test fun refusesSchemaOlderThanSeven() {
        assertEquals(
            "This backup is from an older version of Earnd and cannot be restored safely.",
            BackupCodec.validate(sample.copy(schemaVersion = 6), BackupCodec.MIN_SCHEMA, columns),
        )
    }

    @Test fun insertOrderPutsParentBeforeChild() {
        assertEquals(listOf("habit", "habit_checkin"), BackupCodec.insertOrder(listOf("habit_checkin", "habit")))
    }

    @Test fun insertOrderKeepsUnconstrainedTablesInInputOrder() {
        // The child waits for its parent, so it lands after the later unconstrained table.
        assertEquals(
            listOf("zzz", "habit", "aaa", "habit_checkin"),
            BackupCodec.insertOrder(listOf("zzz", "habit_checkin", "habit", "aaa")),
        )
    }

    @Test fun withRequiredDefaultsFillsMissingRawMs() {
        val row = mapOf<String, Any?>("id" to 1L, "pkg" to "com.example")
        assertEquals(0L, BackupCodec.withRequiredDefaults(row, mapOf("rawMs" to 0L))["rawMs"])
    }

    @Test fun withRequiredDefaultsLeavesMissingTextAlone() {
        // required holds only the INT default the producer now emits; no TEXT entry to fill.
        val row = mapOf<String, Any?>("id" to 1L)
        val result = BackupCodec.withRequiredDefaults(row, mapOf("rawMs" to 0L))
        assertEquals(0L, result["rawMs"])
        assertTrue("kind" !in result)
    }

    @Test fun withRequiredDefaultsLeavesPresentValueUntouched() {
        val row = mapOf<String, Any?>("id" to 1L, "rawMs" to 42L)
        assertEquals(42L, BackupCodec.withRequiredDefaults(row, mapOf("rawMs" to 0L))["rawMs"])
    }

    @Test fun withRequiredDefaultsEmptyRequiredLeavesRowUnchanged() {
        val row = mapOf<String, Any?>("id" to 1L, "rawMs" to 42L)
        assertEquals(row, BackupCodec.withRequiredDefaults(row, emptyMap()))
    }

    @Test fun insertOrderTerminatesOnACycle() {
        val parents = listOf("a" to "b", "b" to "a")
        assertEquals(listOf("a", "b"), BackupCodec.insertOrder(listOf("a", "b"), parents))
    }

    @Test fun deepNestingIsRefusedCleanly() {
        val deep = "[".repeat(1000) + "]".repeat(1000)
        try { BackupCodec.decode(deep); fail("accepted 1000-deep nesting") } catch (_: BackupFormatException) {}
    }

    private val guardColumns = mapOf(
        "setting" to setOf("key", "value"),
        "ledger" to setOf("kind", "sourceKind"),
        "habit" to setOf("scheduleKind", "segment", "checkInMode"),
        "task" to setOf("priority"),
        "alarm_config" to setOf("ownerKind", "style", "nagMode"),
        "app_rule" to setOf("rule"),
        "focus_session" to setOf("state"),
        "nag_state" to setOf("ownerKind"),
    )

    private fun guardData(tables: Map<String, List<Map<String, Any?>>>) = BackupData(7, 0L, tables)

    @Test fun rowCapsRefuseOverCapAndPassAtCap() {
        val settingRows = { n: Int -> (1..n).map { mapOf<String, Any?>("key" to "s.$it", "value" to "x") } }
        val ledgerRows = { n: Int -> (1..n).map { mapOf<String, Any?>("kind" to "EARN_HABIT") } }
        val overSettings = BackupCodec.validate(
            guardData(mapOf("setting" to settingRows(3))), 7, guardColumns,
            maxRowsPerTable = 1_000_000, maxSettingRows = 2,
        )
        assertTrue("setting over cap: $overSettings", overSettings != null && overSettings.contains("too large"))
        val overLedger = BackupCodec.validate(
            guardData(mapOf("ledger" to ledgerRows(3))), 7, guardColumns,
            maxRowsPerTable = 2, maxSettingRows = 10_000,
        )
        assertTrue("ledger over cap: $overLedger", overLedger != null && overLedger.contains("too large"))
        assertNull(
            BackupCodec.validate(
                guardData(mapOf("setting" to settingRows(2), "ledger" to ledgerRows(2))), 7, guardColumns,
                maxRowsPerTable = 2, maxSettingRows = 2,
            ),
        )
    }

    @Test fun unknownEnumValuesAreRefusedPerColumn() {
        val bogus = listOf(
            "ledger" to "kind", "ledger" to "sourceKind",
            "habit" to "scheduleKind", "habit" to "segment", "habit" to "checkInMode",
            "task" to "priority",
            "alarm_config" to "ownerKind", "alarm_config" to "style", "alarm_config" to "nagMode",
            "app_rule" to "rule", "focus_session" to "state", "nag_state" to "ownerKind",
        )
        bogus.forEach { (table, column) ->
            val msg = BackupCodec.validate(
                guardData(mapOf(table to listOf(mapOf(column to "BOGUS")))), 7, guardColumns,
            )
            assertTrue("$table.$column bogus accepted", msg != null && msg.contains("$table.$column"))
        }
        // A non-String enum value is refused too, not just an unknown name.
        val numeric = BackupCodec.validate(
            guardData(mapOf("ledger" to listOf(mapOf<String, Any?>("kind" to 99L)))), 7, guardColumns,
        )
        assertTrue("ledger.kind numeric accepted", numeric != null && numeric.contains("ledger.kind"))
    }

    @Test fun validNullAndMissingEnumValuesPass() {
        // Null owner kind passes; a missing enum key passes (older-schema row).
        assertNull(
            BackupCodec.validate(
                guardData(mapOf("ledger" to listOf(mapOf<String, Any?>("kind" to "EARN_HABIT", "sourceKind" to null)))),
                7, guardColumns,
            ),
        )
        assertNull(
            BackupCodec.validate(
                guardData(mapOf("ledger" to listOf(mapOf<String, Any?>("sourceKind" to "TASK")))),
                7, guardColumns,
            ),
        )
        val allValid = guardData(
            mapOf(
                "ledger" to listOf(mapOf<String, Any?>("kind" to "EARN_HABIT", "sourceKind" to "TASK")),
                "habit" to listOf(mapOf("scheduleKind" to "DAILY", "segment" to "NONE", "checkInMode" to "TAP")),
                "task" to listOf(mapOf("priority" to "HIGH")),
                "alarm_config" to listOf(mapOf("ownerKind" to "HABIT", "style" to "FULL_SCREEN", "nagMode" to "FIXED")),
                "app_rule" to listOf(mapOf("rule" to "LEISURE")),
                "focus_session" to listOf(mapOf("state" to "ACTIVE")),
                "nag_state" to listOf(mapOf("ownerKind" to "TASK"), mapOf("ownerKind" to "HABIT")),
            ),
        )
        assertNull(BackupCodec.validate(allValid, 7, guardColumns))
        // nag_state: null and missing ownerKind pass (older-schema rows).
        assertNull(BackupCodec.validate(
            guardData(mapOf("nag_state" to listOf(mapOf<String, Any?>("ownerKind" to null)))), 7, guardColumns))
        assertNull(BackupCodec.validate(
            guardData(mapOf("nag_state" to listOf(emptyMap<String, Any?>()))), 7, guardColumns))
    }
}
