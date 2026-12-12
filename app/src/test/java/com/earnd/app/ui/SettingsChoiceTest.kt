package com.earnd.app.ui

import com.earnd.app.ui.settings.chipValues
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsChoiceTest {
    @Test fun valueInTheListLeavesItUntouched() =
        assertEquals(listOf(0, 5, 15, 30), chipValues(listOf(0, 5, 15, 30), 5))

    @Test fun valueOffTheListGetsItsOwnSortedChip() =
        assertEquals(listOf(0, 5, 12, 15, 30), chipValues(listOf(0, 5, 15, 30), 12))

    @Test fun valueOffTheListSortsToTheEnd() =
        assertEquals(45, chipValues(listOf(0, 15, 30), 45).last())

    @Test fun everyStoredValueIsOfferedAsAChip() {
        for (base in listOf(listOf(0, 15, 30, 60, 120), listOf(0, 5, 15, 30))) {
            for (x in base + 12) assertTrue(x in chipValues(base, x))
        }
    }
}
