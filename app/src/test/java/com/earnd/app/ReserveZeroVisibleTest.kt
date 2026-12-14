package com.earnd.app

import com.earnd.app.data.entity.LedgerEntryEntity
import com.earnd.app.data.entity.LedgerKind
import com.earnd.app.ui.home.headroomNow
import com.earnd.app.ui.home.reserveLotLines
import com.earnd.app.ui.home.reserveZeroVisible
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReserveZeroVisibleTest {
    @Test fun emptyReserveAfterADeadWeekShows() = assertTrue(reserveZeroVisible(reserveMin = 0, earned7 = 0))

    @Test fun nonzeroReserveHides() = assertFalse(reserveZeroVisible(reserveMin = 1, earned7 = 0))

    @Test fun nonzeroEarnedHides() = assertFalse(reserveZeroVisible(reserveMin = 0, earned7 = 1))

    @Test fun negativeWeekShows() = assertTrue(reserveZeroVisible(reserveMin = 0, earned7 = -30))

    // ---- the purse, lot by lot ----

    private fun lot(remaining: Int, expiresAt: Long?) =
        LedgerEntryEntity(at = 0, kind = LedgerKind.RESERVE, minutes = remaining, periodKey = 0, expiresAt = expiresAt, remaining = remaining)

    private val day = 24 * 60 * 60 * 1000L
    private val now = 1_700_000_000_000L

    @Test fun lotDaysRoundUpAndSpentLotsDrop() {
        val lines = reserveLotLines(
            listOf(
                lot(remaining = 6, expiresAt = now + 6 * day + 23 * 60 * 60 * 1000),
                lot(remaining = 3, expiresAt = now + 60 * 60 * 1000),
                lot(remaining = 0, expiresAt = now + day),
            ),
            now,
        )
        assertEquals(listOf(6 to 7, 3 to 1), lines.map { it.minutes to it.daysLeft })
    }

    @Test fun lotsSharingTheRoundedExpiryMergeIntoOneLine() {
        val lines = reserveLotLines(
            listOf(
                lot(remaining = 1, expiresAt = now + 6 * day + 23 * 60 * 60 * 1000),
                lot(remaining = 13, expiresAt = now + 6 * day + 20 * 60 * 60 * 1000),
            ),
            now,
        )
        assertEquals(listOf(14 to 7), lines.map { it.minutes to it.daysLeft })
    }

    @Test fun headroomIsTheSweepCapMinusHeld() {
        assertEquals(2, headroomNow(reserveMaxMin = 20, earned7 = 30, reserveMin = 4)) // a fifth of 30 is 6; 6 - 4 held
        assertEquals(0, headroomNow(reserveMaxMin = 20, earned7 = 30, reserveMin = 12))
        assertEquals(0, headroomNow(reserveMaxMin = 0, earned7 = 300, reserveMin = 0))
        assertNull(headroomNow(reserveMaxMin = 20, earned7 = null, reserveMin = 4))
    }
}
