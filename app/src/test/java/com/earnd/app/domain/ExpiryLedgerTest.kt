package com.earnd.app.domain

import com.earnd.app.data.entity.LedgerKind
import com.earnd.app.data.entity.OwnerKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ExpiryLedgerTest {
    private val h = 3_600_000L
    private fun lot(id: Long, atH: Long, rem: Int, ttlH: Long = 24, src: Long? = null) =
        Lot(id, atH * h, (atH + ttlH) * h, rem, if (src != null) OwnerKind.HABIT else null, src)

    @Test fun balanceSumsUnexpiredOnly() {
        val lots = listOf(lot(1, 0, 10), lot(2, 10, 5))
        assertEquals(15, ExpiryLedger.balance(lots, 23 * h))
        assertEquals(5, ExpiryLedger.balance(lots, 25 * h))
        assertEquals(0, ExpiryLedger.balance(lots, 40 * h))
    }

    @Test fun expiryBoundaryIsExclusive() {
        val lots = listOf(lot(1, 0, 10))
        assertEquals(10, ExpiryLedger.balance(lots, 24 * h - 1))
        assertEquals(0, ExpiryLedger.balance(lots, 24 * h))
    }

    @Test fun nextExpiryGroupsSameMinute() {
        val lots = listOf(
            Lot(1, 0, 24 * h + 5_000, 4), Lot(2, 0, 24 * h + 50_000, 3), Lot(3, 0, 30 * h, 9),
        )
        val n = ExpiryLedger.nextExpiry(lots, 1 * h)!!
        assertEquals(24 * h + 5_000, n.at)
        assertEquals(7, n.minutes)
        assertNull(ExpiryLedger.nextExpiry(lots, 31 * h))
        assertNull(ExpiryLedger.nextExpiry(emptyList(), 0))
    }

    @Test fun spendIsFifoAndPartial() {
        val lots = listOf(lot(2, 5, 10), lot(1, 0, 6))
        val c = ExpiryLedger.spend(lots, 6 * h, 8)!!
        assertEquals(mapOf(1L to 0, 2L to 8), c.remaining)
        assertEquals(29 * h, c.lastExpiresAt)
    }

    @Test fun spendReportsEarliestTouchedExpiry() {
        val lots = listOf(Lot(1, 0, 100, 10), Lot(2, 0, 200, 10))
        val c = ExpiryLedger.spend(lots, 0, 15)!!
        assertEquals(mapOf(1L to 0, 2L to 5), c.remaining)
        assertEquals(100L, c.firstExpiresAt)
        assertEquals(200L, c.lastExpiresAt)
    }

    @Test fun spendReportsMinExpiryNotFirstTouched() {
        // The soonest expiry is spent first; the refund must take the earliest expiry drawn, not the
        // last-touched lot's own.
        val lots = listOf(Lot(1, 0, 500, 10), Lot(2, 10, 50, 10), Lot(3, 20, 900, 10))
        val c = ExpiryLedger.spend(lots, 20, 25)!!
        assertEquals(mapOf(2L to 0, 1L to 0, 3L to 5), c.remaining)
        assertEquals(50L, c.firstExpiresAt)
        assertEquals(900L, c.lastExpiresAt)
    }

    @Test fun spendSkipsExpiredLots() {
        val lots = listOf(lot(1, 0, 10), lot(2, 5, 10))
        val c = ExpiryLedger.spend(lots, 25 * h, 4)!!
        assertEquals(mapOf(2L to 6), c.remaining)
    }

    @Test fun spendRefusedWhenNotEnoughUnexpired() {
        val lots = listOf(lot(1, 0, 10), lot(2, 5, 3))
        assertNull(ExpiryLedger.spend(lots, 25 * h, 4))
        assertNull(ExpiryLedger.spend(lots, 1 * h, 14))
        assertNull(ExpiryLedger.spend(lots, 1 * h, 0))
        assertEquals(mapOf(1L to 0, 2L to 0), ExpiryLedger.spend(lots, 1 * h, 13)!!.remaining)
    }

    @Test fun undoRemovesUnspentOfSourceOnly() {
        val lots = listOf(lot(1, 0, 10, src = 7), lot(2, 1, 5, src = 8))
        val c = ExpiryLedger.undo(lots, 2 * h, OwnerKind.HABIT, 7, 10)
        assertEquals(mapOf(1L to 0), c.remaining)
    }

    @Test fun undoAfterPartialSpendTakesDeficitFromOthers() {
        // source 7 earned 10 and 4 are left (6 spent); another entry holds 8
        val lots = listOf(lot(1, 0, 4, src = 7), lot(2, 1, 8, src = 8))
        val c = ExpiryLedger.undo(lots, 2 * h, OwnerKind.HABIT, 7, 10)
        assertEquals(mapOf(1L to 0, 2L to 2), c.remaining)
    }

    @Test fun undoDeficitCappedAtBalance() {
        val lots = listOf(lot(1, 0, 0, src = 7), lot(2, 1, 2, src = 8))
        val c = ExpiryLedger.undo(lots, 2 * h, OwnerKind.HABIT, 7, 10)
        assertEquals(mapOf(2L to 0), c.remaining)
    }

    @Test fun undoOfExpiredUnspentCostsNothing() {
        val lots = listOf(lot(1, 0, 10, src = 7), lot(2, 30, 5, src = 8))
        val c = ExpiryLedger.undo(lots, 40 * h, OwnerKind.HABIT, 7, 10)
        assertEquals(mapOf(1L to 0), c.remaining)
    }

    @Test fun undoNonPositiveNetDoesNothing() {
        assertEquals(emptyMap<Long, Int>(), ExpiryLedger.undo(listOf(lot(1, 0, 5, src = 7)), h, OwnerKind.HABIT, 7, 0).remaining)
    }

    @Test fun undoReportsReserveTaken() {
        // F5: the deficit (10 net - 4 unspent) lands on the reserve lot.
        val lots = listOf(lot(1, 0, 4, src = 7), Lot(9, Long.MAX_VALUE, Long.MAX_VALUE, 8, kind = LedgerKind.RESERVE))
        val c = ExpiryLedger.undo(lots, 2 * h, OwnerKind.HABIT, 7, 10)
        assertEquals(mapOf(1L to 0, 9L to 2), c.remaining)
        assertEquals(6, c.reserveTaken)
        assertEquals(0, c.uncovered)
    }

    @Test fun undoReportsNoReserveTakenWhenEarnLotsCoverDeficit() {
        // Opposite branch: an ordinary lot covers the deficit, the reserve is never touched.
        val lots = listOf(lot(1, 0, 4, src = 7), lot(2, 1, 8, src = 8),
            Lot(9, Long.MAX_VALUE, Long.MAX_VALUE, 8, kind = LedgerKind.RESERVE))
        val c = ExpiryLedger.undo(lots, 2 * h, OwnerKind.HABIT, 7, 10)
        assertEquals(mapOf(1L to 0, 2L to 2), c.remaining)
        assertEquals(0, c.reserveTaken)
    }

    @Test fun reserveIsSpentAfterEveryOtherLotEvenWhenItDiesLast() {
        // A reserve lives a week; a lot earned later still pays first.
        val reserve = Lot(9, 0, 7 * 24 * h, 5, kind = LedgerKind.RESERVE)
        val base = Lot(2, 5 * h, 6 * h, 5)
        val c = ExpiryLedger.spend(listOf(reserve, base), 5 * h + 1, 5)!!
        assertEquals(mapOf(2L to 0), c.remaining)
    }

    @Test fun nextExpiryNeverReportsTheReserve() {
        val reserve = Lot(9, 0, 7 * 24 * h, 5, kind = LedgerKind.RESERVE)
        assertNull(ExpiryLedger.nextExpiry(listOf(reserve), 0))
        val base = Lot(1, 0, 24 * h, 4)
        assertEquals(24 * h, ExpiryLedger.nextExpiry(listOf(reserve, base), 0)!!.at)
        // A legacy reserve carrying the old Long.MAX_VALUE stamp must not become the hero's line.
        assertNull(ExpiryLedger.nextExpiry(listOf(Lot(8, 0, Long.MAX_VALUE, 3, kind = LedgerKind.RESERVE)), 0))
    }

    @Test fun spendTakesTheSoonestExpiryBeforeTheOlderLot() {
        val older = Lot(1, 0, 30 * h, 5) // earned first, dies later
        val sooner = Lot(2, 1 * h, 20 * h, 5) // earned later, dies first
        val c = ExpiryLedger.spend(listOf(older, sooner), 2 * h, 5)!!
        assertEquals(mapOf(2L to 0), c.remaining)
    }

    @Test fun refundExpiry() {
        assertEquals(10L, ExpiryLedger.refundExpiry(10, 5))
        assertNull(ExpiryLedger.refundExpiry(10, 10))
        assertNull(ExpiryLedger.refundExpiry(null, 5))
    }
}
