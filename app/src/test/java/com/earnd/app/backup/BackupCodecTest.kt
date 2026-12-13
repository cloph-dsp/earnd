package com.earnd.app.backup

import com.earnd.app.i18n.TestStr
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class BackupCodecTest {
    @Before fun english() = TestStr.install()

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
            "This backup is from an older version of earnd and cannot be restored safely.",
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
}
