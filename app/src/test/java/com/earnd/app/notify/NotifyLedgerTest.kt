package com.earnd.app.notify

import com.earnd.app.data.entity.LedgerEntryEntity
import com.earnd.app.data.entity.LedgerKind
import com.earnd.app.domain.TimeBank
import com.earnd.app.i18n.TestStr
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class NotifyLedgerTest {

    private val since = 1_000L

    @Before fun strings() = TestStr.install()
    @After fun uninstallStrings() = TestStr.uninstall()

    private fun entry(at: Long, kind: LedgerKind, minutes: Int, sourceId: Long? = null) =
        LedgerEntryEntity(at = at, kind = kind, minutes = minutes, periodKey = 0, sourceId = sourceId)

    @Test
    fun meteredAppUseCountsAsSpent() {
        val rows = listOf(
            entry(since + 1, LedgerKind.SPEND, -10),
            entry(since + 2, LedgerKind.METER, -7),
            entry(since - 1, LedgerKind.SPEND, -99), // yesterday
            entry(since + 3, LedgerKind.RESET, -50), // a reset is not leisure
        )
        assertEquals(17, NotifyReceiver.usedMinutes(rows, since))
    }

    @Test
    fun earningsNetOutUndosAndIgnoreResets() {
        val rows = listOf(
            entry(since + 1, LedgerKind.EARN_HABIT, 10),
            entry(since + 2, LedgerKind.EARN_TASK, 20),
            entry(since + 3, LedgerKind.COMEBACK, 5),
            entry(since + 4, LedgerKind.UNDO, -8),
            entry(since + 5, LedgerKind.RESET, 40),
            entry(since - 1, LedgerKind.EARN_HABIT, 100), // yesterday
        )
        assertEquals(27, NotifyReceiver.earnedMinutes(rows, since))
    }

    @Test
    fun aBonusMinuteIsStillEarned() {
        val rows = listOf(
            entry(since + 1, LedgerKind.EARN_BONUS, 10), // the overflow or the all-done lump
            entry(since + 2, LedgerKind.UNDO, -4),
        )
        assertEquals(6, NotifyReceiver.earnedMinutes(rows, since))
    }

    @Test
    fun usedNetsAdjustRefund() {
        val rows = listOf(
            entry(since + 1, LedgerKind.SPEND, -60),
            entry(since + 2, LedgerKind.ADJUST, 59),
        )
        assertEquals(1, NotifyReceiver.usedMinutes(rows, since))
    }

    @Test
    fun usedExcludesPeriodCarry() {
        val rows = listOf(
            entry(since + 1, LedgerKind.SPEND, -30),
            entry(since + 2, LedgerKind.ADJUST, 120, sourceId = TimeBank.PERIOD_CARRY_SOURCE_ID),
        )
        // A period-carry adjustment is moved balance, not a refund: used stays 30.
        assertEquals(30, NotifyReceiver.usedMinutes(rows, since))
        // A genuine refund (null source) still nets.
        assertEquals(1, NotifyReceiver.usedMinutes(listOf(
            entry(since + 1, LedgerKind.SPEND, -30),
            entry(since + 2, LedgerKind.ADJUST, 29),
        ), since))
    }

    @Test
    fun usedNeverNegativeOnRefundOnlyDay() {
        val rows = listOf(entry(since + 1, LedgerKind.ADJUST, 59))
        assertEquals(0, NotifyReceiver.usedMinutes(rows, since))
    }

    @Test
    fun usedAndEarnedExcludeFutureRows() {
        val until = since + 100
        val rows = listOf(
            entry(since + 1, LedgerKind.SPEND, -10),
            entry(until, LedgerKind.SPEND, -99),
            entry(until + 50, LedgerKind.SPEND, -99),
            entry(since + 2, LedgerKind.EARN_HABIT, 20),
            entry(until, LedgerKind.EARN_HABIT, 50),
        )
        assertEquals(10, NotifyReceiver.usedMinutes(rows, since, until))
        assertEquals(20, NotifyReceiver.earnedMinutes(rows, since, until))
    }

    @Test
    fun aReserveRowBecomesTheKeptLine() {
        val rows = listOf(
            entry(since + 1, LedgerKind.EARN_HABIT, 30),
            entry(since + 2, LedgerKind.RESERVE, 6),
            entry(since - 1, LedgerKind.RESERVE, 99), // kept yesterday
        )
        val kept = NotifyReceiver.keptMinutes(rows, since)
        assertEquals(6, kept)
        val msg = NotifyText.report(listOf(HabitLine("Read", 1, 1)), 0, 30, keptMinutes = kept)!!
        assertTrue(msg.body, msg.body.contains("Kept 6 min in reserve"))
    }

    @Test
    fun noReserveRowLeavesTheReportUnchanged() {
        val rows = listOf(entry(since + 1, LedgerKind.EARN_HABIT, 30))
        assertEquals(0, NotifyReceiver.keptMinutes(rows, since))
        val msg = NotifyText.report(listOf(HabitLine("Read", 1, 1)), 0, 30)!!
        assertFalse(msg.body, msg.body.contains("reserve"))
    }
}
