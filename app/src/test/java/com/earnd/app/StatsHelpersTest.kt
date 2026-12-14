package com.earnd.app

import com.earnd.app.data.Settings
import com.earnd.app.data.entity.CheckInEntity
import com.earnd.app.data.entity.LedgerEntryEntity
import com.earnd.app.data.entity.LedgerKind
import com.earnd.app.data.entity.OwnerKind
import com.earnd.app.data.entity.ResetPeriod
import com.earnd.app.domain.TimeBank
import com.earnd.app.i18n.Str
import com.earnd.app.i18n.TestStr
import com.earnd.app.ui.stats.SourceNet
import com.earnd.app.ui.stats.barSpFor
import com.earnd.app.ui.stats.checkInsByDay
import com.earnd.app.ui.stats.earnedByDay
import com.earnd.app.ui.stats.earnedHeadline
import com.earnd.app.ui.stats.exceptionsRes
import com.earnd.app.ui.stats.expiredUnused
import com.earnd.app.ui.stats.habitPaidLines
import com.earnd.app.ui.stats.headlineSpFor
import com.earnd.app.ui.stats.paidByWeek
import com.earnd.app.ui.stats.paidTop
import com.earnd.app.ui.stats.perSourceNets
import com.earnd.app.ui.stats.shareWeekText
import com.earnd.app.ui.stats.showWeekBarsDiverge
import com.earnd.app.ui.stats.showWeekEmpty
import com.earnd.app.ui.stats.showWeekNetsZero
import com.earnd.app.ui.stats.spentByDay
import com.earnd.app.ui.stats.spentNet
import com.earnd.app.ui.stats.statsSince
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset

class StatsHelpersTest {
    @Before fun strings() = TestStr.install()
    @After fun uninstallStrings() = TestStr.uninstall()

    private val weekStart = LocalDate.of(2026, 1, 5) // a Monday
    private val days = (0..6).map { weekStart.plusDays(it.toLong()) }
    private fun dayOf(at: Long): LocalDate = Instant.ofEpochMilli(at).atZone(ZoneOffset.UTC).toLocalDate()
    private fun at(t: LocalDateTime): Long = utc(t)
    private fun row(at: Long, kind: LedgerKind, minutes: Int, expiresAt: Long? = null, remaining: Int = 0, sourceKind: OwnerKind? = null, sourceId: Long? = null) =
        LedgerEntryEntity(at = at, kind = kind, minutes = minutes, periodKey = 0, expiresAt = expiresAt, remaining = remaining, sourceKind = sourceKind, sourceId = sourceId)

    @Test fun earnedByDayCountsAnEarnPastTheThousandthNewestRow() {
        val earn = row(at(LocalDateTime.of(2026, 1, 5, 8, 0)), LedgerKind.EARN_HABIT, 60)
        // Oldest first, exactly as observeSince returns: 1200 metered rows make the earn the 1201st.
        val meters = (0 until 1200).map {
            row(at(LocalDateTime.of(2026, 1, 6, 0, 0)) + it * 60_000L, LedgerKind.METER, -1)
        }
        val rows = listOf(earn) + meters
        assertEquals(60, earnedByDay(rows, days, ::dayOf).values.sum())
        // The cap this replaces would have dropped it: it is older than the 1000 newest rows.
        assertTrue(rows.sortedByDescending { it.at }.take(1000).none { it.kind == LedgerKind.EARN_HABIT })
    }

    @Test fun earnedHeadlineFloorsPerSourceNotGlobally() {
        val monday = at(LocalDateTime.of(2026, 1, 5, 9, 0))
        val tuesday = at(LocalDateTime.of(2026, 1, 6, 9, 0))
        // Habit A earns +30 in-window; habit B's -60 UNDO (of B's pre-window earn, other source)
        // floors B at 0 on its own. Old global earnedNet read 0 here; the headline must read 30.
        val rows = listOf(
            row(at(LocalDateTime.of(2026, 1, 4, 9, 0)), LedgerKind.EARN_HABIT, 60, sourceKind = OwnerKind.HABIT, sourceId = 8),
            row(monday, LedgerKind.EARN_HABIT, 30, sourceKind = OwnerKind.HABIT, sourceId = 7),
            row(monday, LedgerKind.UNDO, -60, sourceKind = OwnerKind.HABIT, sourceId = 8),
        )
        assertEquals(30, earnedHeadline(paidByWeek(rows, days, ::dayOf)))
        // Single-source variant (+30/-60 same habit) nets to 0, as before.
        val single = listOf(
            row(monday, LedgerKind.EARN_HABIT, 30, sourceKind = OwnerKind.HABIT, sourceId = 7),
            row(tuesday, LedgerKind.UNDO, -60, sourceKind = OwnerKind.HABIT, sourceId = 7),
        )
        assertEquals(0, earnedHeadline(paidByWeek(single, days, ::dayOf)))
        // The per-day bar stays floored: Monday still reads 30.
        assertEquals(30, earnedByDay(single, days, ::dayOf)[weekStart.toEpochDay()])
    }

    @Test fun earnedHeadlineEqualsPaidComponents() {
        val monday = at(LocalDateTime.of(2026, 1, 5, 9, 0))
        val rows = listOf(
            row(monday, LedgerKind.EARN_HABIT, 45, sourceKind = OwnerKind.HABIT, sourceId = 7),
            row(monday, LedgerKind.UNDO, -15, sourceKind = OwnerKind.HABIT, sourceId = 7),
            row(monday, LedgerKind.COMEBACK, 10, sourceKind = OwnerKind.HABIT, sourceId = 8),
            row(monday, LedgerKind.EARN_TASK, 20, sourceKind = OwnerKind.TASK),
            row(monday, LedgerKind.UNDO, -5, sourceKind = OwnerKind.TASK),
            row(monday, LedgerKind.EARN_HABIT, 40, sourceKind = OwnerKind.HABIT, sourceId = -6),
        )
        val paid = paidByWeek(rows, days, ::dayOf)
        assertEquals(paid.habits + paid.tasks + paid.comeback + paid.lump, earnedHeadline(paid))
        assertEquals(95, earnedHeadline(paid)) // 30 habits + 15 tasks + 10 comeback + 40 lump
    }

    @Test fun bonusMintsCountAsEarnedInTheWeek() {
        val monday = at(LocalDateTime.of(2026, 1, 5, 9, 0))
        val rows = listOf(
            row(monday, LedgerKind.EARN_BONUS, 10, sourceKind = OwnerKind.HABIT, sourceId = 7), // overflow
            row(monday, LedgerKind.EARN_BONUS, 10, sourceKind = OwnerKind.HABIT, sourceId = -6), // the day lump
        )
        val paid = paidByWeek(rows, days, ::dayOf)
        assertEquals(10, paid.habits) // overflow is habit minutes
        assertEquals(10, paid.lump) // the lump keeps its own line
        assertEquals(20, earnedByDay(rows, days, ::dayOf)[weekStart.toEpochDay()])
        assertEquals(20, earnedHeadline(paid))
    }

    @Test fun spentNetNetsCrossDayRefund() {
        val rows = listOf(
            row(at(LocalDateTime.of(2026, 1, 5, 9, 0)), LedgerKind.SPEND, -60),
            row(at(LocalDateTime.of(2026, 1, 6, 9, 0)), LedgerKind.ADJUST, 59),
        )
        assertEquals(1, spentNet(rows, days, ::dayOf))
    }

    @Test fun spentNetExcludesPeriodCarry() {
        val monday = at(LocalDateTime.of(2026, 1, 5, 9, 0))
        val rows = listOf(
            row(monday, LedgerKind.SPEND, -60),
            row(monday, LedgerKind.ADJUST, 120, sourceId = TimeBank.PERIOD_CARRY_SOURCE_ID),
        )
        // A period-carry adjustment is moved balance, not a refund: spent stays 60.
        assertEquals(60, spentNet(rows, days, ::dayOf))
        // A genuine refund (null source) still nets.
        assertEquals(1, spentNet(listOf(
            row(monday, LedgerKind.SPEND, -60),
            row(monday, LedgerKind.ADJUST, 59),
        ), days, ::dayOf))
    }

    @Test fun spentByDayExcludesPeriodCarry() {
        val monday = at(LocalDateTime.of(2026, 1, 5, 9, 0))
        val rows = listOf(
            row(monday, LedgerKind.SPEND, -60),
            row(monday, LedgerKind.ADJUST, 120, sourceId = TimeBank.PERIOD_CARRY_SOURCE_ID),
        )
        assertEquals(60, spentByDay(rows, days, ::dayOf)[weekStart.toEpochDay()])
        // A genuine refund (null source) still nets to the floor.
        val refund = spentByDay(listOf(
            row(monday, LedgerKind.SPEND, -60),
            row(at(LocalDateTime.of(2026, 1, 6, 9, 0)), LedgerKind.ADJUST, 59),
        ), days, ::dayOf)
        assertEquals(60, refund[weekStart.toEpochDay()])
        assertEquals(0, refund[weekStart.plusDays(1).toEpochDay()])
    }

    @Test fun spentByDayFloorsRefundDayAtZero() {
        val rows = listOf(
            row(at(LocalDateTime.of(2026, 1, 5, 9, 0)), LedgerKind.SPEND, -60),
            row(at(LocalDateTime.of(2026, 1, 6, 9, 0)), LedgerKind.ADJUST, 59),
        )
        val byDay = spentByDay(rows, days, ::dayOf)
        assertEquals(60, byDay[weekStart.toEpochDay()])
        assertEquals(0, byDay[weekStart.plusDays(1).toEpochDay()])
    }

    @Test fun earnedHeadlineAndSpentNetIgnoreRowsOutsideWindow() {
        val rows = listOf(
            row(at(LocalDateTime.of(2026, 1, 5, 9, 0)), LedgerKind.EARN_HABIT, 30, sourceKind = OwnerKind.HABIT, sourceId = 7),
            row(at(LocalDateTime.of(2026, 1, 6, 9, 0)), LedgerKind.UNDO, -10, sourceKind = OwnerKind.HABIT, sourceId = 7),
            row(at(LocalDateTime.of(2026, 1, 4, 9, 0)), LedgerKind.EARN_HABIT, 50, sourceKind = OwnerKind.HABIT, sourceId = 7),
            row(at(LocalDateTime.of(2026, 1, 5, 9, 0)), LedgerKind.SPEND, -40),
            row(at(LocalDateTime.of(2026, 1, 6, 9, 0)), LedgerKind.ADJUST, 10),
            row(at(LocalDateTime.of(2026, 1, 4, 9, 0)), LedgerKind.SPEND, -99),
        )
        assertEquals(20, earnedHeadline(paidByWeek(rows, days, ::dayOf)))
        assertEquals(30, spentNet(rows, days, ::dayOf))
    }

    @Test fun expiredUnusedCountsALotEarnedBeforeTheWeek() {
        val now = at(LocalDateTime.of(2026, 1, 11, 20, 0))
        val earnedBeforeWeek = row(
            at(LocalDateTime.of(2026, 1, 4, 19, 0)), LedgerKind.EARN_HABIT, 30,
            expiresAt = at(LocalDateTime.of(2026, 1, 11, 18, 0)), remaining = 30,
        )
        assertEquals(30, expiredUnused(listOf(earnedBeforeWeek), days, now, ::dayOf))
        // Spent-out and not-yet-expired lots contribute nothing.
        assertEquals(0, expiredUnused(listOf(earnedBeforeWeek.copy(remaining = 0)), days, now, ::dayOf))
    }

    @Test fun statsSinceCoversTheWidestStoredLifetime() {
        val start = 1_000_000_000L
        // A stored rolling document may still hold 14-day lots, so the fetch reaches the old window
        // however short the live setting is now.
        listOf(1, 24, 336).forEach { h ->
            assertEquals(start - Settings.STATS_ROLLING_LOOKBACK_HOURS * 3_600_000L, statsSince(start, Settings(rollingExpiryHours = h)))
        }
        // Every other mode keeps one spare day: a lot earned yesterday dies at today's midnight, inside the week.
        listOf(ResetPeriod.DAILY, ResetPeriod.WEEKLY).forEach { p ->
            assertEquals(start - 24 * 3_600_000L, statsSince(start, Settings(resetPeriod = p)))
        }
        assertEquals(336, Settings.STATS_ROLLING_LOOKBACK_HOURS)
    }

    @Test fun expiredUnusedIgnoresTheReserveItSalvaged() {
        val now = at(LocalDateTime.of(2026, 1, 11, 20, 0))
        // One expired base lot: 30 minutes left, 10 of which the purse kept. Counting the RESERVE
        // lot as well would bill one expiry twice, so the row is excluded.
        val rows = listOf(
            row(at(LocalDateTime.of(2026, 1, 10, 8, 0)), LedgerKind.EARN_HABIT, 30,
                expiresAt = at(LocalDateTime.of(2026, 1, 11, 0, 0)), remaining = 30),
            row(at(LocalDateTime.of(2026, 1, 11, 0, 0)), LedgerKind.RESERVE, 10,
                expiresAt = at(LocalDateTime.of(2026, 1, 18, 0, 0)), remaining = 10),
        )
        assertEquals(30, expiredUnused(rows, days, now, ::dayOf))
        // A reserve lot that does expire inside the week still says nothing about wasted minutes.
        val expiredReserve = rows.last().copy(expiresAt = at(LocalDateTime.of(2026, 1, 11, 12, 0)))
        assertEquals(30, expiredUnused(rows.dropLast(1) + expiredReserve, days, now, ::dayOf))
    }

    @Test fun paidByWeekNetsTaskUndo() {
        val monday = at(LocalDateTime.of(2026, 1, 5, 9, 0))
        val rows = listOf(
            row(monday, LedgerKind.EARN_TASK, 30, sourceKind = OwnerKind.TASK),
            row(monday, LedgerKind.UNDO, -30, sourceKind = OwnerKind.TASK),
            row(monday, LedgerKind.UNDO, -30, sourceKind = OwnerKind.HABIT),
            row(at(LocalDateTime.of(2026, 1, 4, 9, 0)), LedgerKind.EARN_TASK, 20, sourceKind = OwnerKind.TASK),
        )
        // A task undone nets to zero, a habit undo is not the tasks figure, and last week's earn is out.
        assertEquals(0, paidByWeek(rows, days, ::dayOf).tasks)
        assertEquals(30, paidByWeek(rows.filter { it.kind != LedgerKind.UNDO }, days, ::dayOf).tasks)
    }

    @Test fun paidByWeekFloorsTaskAndLumpUndoPerSource() {
        val monday = at(LocalDateTime.of(2026, 1, 5, 9, 0))
        // In-window UNDO of a pre-window completion (src1) floors src1 alone: it must not
        // erase src2's in-window earn. The old global floor read 10 here.
        val rows = listOf(
            row(at(LocalDateTime.of(2026, 1, 4, 9, 0)), LedgerKind.EARN_TASK, 20, sourceKind = OwnerKind.TASK, sourceId = 1),
            row(monday, LedgerKind.UNDO, -20, sourceKind = OwnerKind.TASK, sourceId = 1),
            row(monday, LedgerKind.EARN_TASK, 30, sourceKind = OwnerKind.TASK, sourceId = 2),
        )
        assertEquals(30, paidByWeek(rows, days, ::dayOf).tasks)
        // Same per pseudo-source for the lump: an undo on day -6 must not erase day -7.
        val lumpRows = listOf(
            row(monday, LedgerKind.UNDO, -20, sourceKind = OwnerKind.HABIT, sourceId = -6),
            row(monday, LedgerKind.EARN_HABIT, 30, sourceKind = OwnerKind.HABIT, sourceId = -7),
        )
        assertEquals(30, paidByWeek(lumpRows, days, ::dayOf).lump)
    }

    @Test fun paidByWeekNetsAllDoneLump() {
        val monday = at(LocalDateTime.of(2026, 1, 5, 9, 0))
        val tuesday = at(LocalDateTime.of(2026, 1, 6, 9, 0))
        // Negative ids are the day pseudo-source; a habit check-in id is positive.
        assertEquals(0, paidByWeek(listOf(
            row(monday, LedgerKind.EARN_HABIT, 40, sourceKind = OwnerKind.HABIT, sourceId = -6),
            row(monday, LedgerKind.UNDO, -40, sourceKind = OwnerKind.HABIT, sourceId = -6),
        ), days, ::dayOf).lump)
        assertEquals(50, paidByWeek(listOf(
            row(monday, LedgerKind.EARN_HABIT, 30, sourceKind = OwnerKind.HABIT, sourceId = -6),
            row(tuesday, LedgerKind.EARN_HABIT, 20, sourceKind = OwnerKind.HABIT, sourceId = -7),
        ), days, ::dayOf).lump)
        // A habit check-in, and its undo, are not the lump.
        assertEquals(0, paidByWeek(listOf(
            row(monday, LedgerKind.EARN_HABIT, 15, sourceKind = OwnerKind.HABIT, sourceId = 7),
        ), days, ::dayOf).lump)
        assertEquals(0, paidByWeek(listOf(
            row(monday, LedgerKind.UNDO, -15, sourceKind = OwnerKind.HABIT, sourceId = 7),
        ), days, ::dayOf).lump)
        // A lump paid last week is out of this week.
        assertEquals(0, paidByWeek(listOf(
            row(at(LocalDateTime.of(2026, 1, 4, 9, 0)), LedgerKind.EARN_HABIT, 40, sourceKind = OwnerKind.HABIT, sourceId = -5),
        ), days, ::dayOf).lump)
    }

    @Test fun paidByWeekCountsOrphanHabitEarnInHabits() {
        val monday = at(LocalDateTime.of(2026, 1, 5, 9, 0))
        // Source id 999 is a check-in whose habit no longer exists: the ledger-only total still counts it.
        assertEquals(45, paidByWeek(listOf(
            row(monday, LedgerKind.EARN_HABIT, 45, sourceKind = OwnerKind.HABIT, sourceId = 999),
        ), days, ::dayOf).habits)
        // Last week's orphan earn is out of this week.
        assertEquals(0, paidByWeek(listOf(
            row(at(LocalDateTime.of(2026, 1, 4, 9, 0)), LedgerKind.EARN_HABIT, 45, sourceKind = OwnerKind.HABIT, sourceId = 999),
        ), days, ::dayOf).habits)
    }

    @Test fun paidByWeekHabitsNetsUndoAndExcludesLump() {
        val monday = at(LocalDateTime.of(2026, 1, 5, 9, 0))
        assertEquals(30, paidByWeek(listOf(
            row(monday, LedgerKind.EARN_HABIT, 45, sourceKind = OwnerKind.HABIT, sourceId = 999),
            row(monday, LedgerKind.UNDO, -15, sourceKind = OwnerKind.HABIT, sourceId = 999),
        ), days, ::dayOf).habits)
        // Negative pseudo-source rows are the lump, never habit minutes.
        val lumpOnly = paidByWeek(listOf(
            row(monday, LedgerKind.EARN_HABIT, 40, sourceKind = OwnerKind.HABIT, sourceId = -6),
            row(monday, LedgerKind.UNDO, -10, sourceKind = OwnerKind.HABIT, sourceId = -6),
        ), days, ::dayOf)
        assertEquals(0, lumpOnly.habits)
        assertEquals(30, lumpOnly.lump)
    }

    @Test fun paidByWeekComebackUndoDoesNotDragHabits() {
        val monday = at(LocalDateTime.of(2026, 1, 5, 9, 0))
        val paid = paidByWeek(listOf(
            row(monday, LedgerKind.EARN_HABIT, 50, sourceKind = OwnerKind.HABIT, sourceId = 7),
            row(monday, LedgerKind.COMEBACK, 10, sourceKind = OwnerKind.HABIT, sourceId = 7),
            row(monday, LedgerKind.UNDO, -60, sourceKind = OwnerKind.HABIT, sourceId = 7),
            row(monday, LedgerKind.EARN_HABIT, 30, sourceKind = OwnerKind.HABIT, sourceId = 8),
        ), days, ::dayOf)
        assertEquals(30, paid.habits)
        assertEquals(0, paid.comeback)
    }

    @Test fun paidByWeekComebackPartialUndoAttributesToComebackFirst() {
        val monday = at(LocalDateTime.of(2026, 1, 5, 9, 0))
        val paid = paidByWeek(listOf(
            row(monday, LedgerKind.EARN_HABIT, 50, sourceKind = OwnerKind.HABIT, sourceId = 7),
            row(monday, LedgerKind.COMEBACK, 10, sourceKind = OwnerKind.HABIT, sourceId = 7),
            row(monday, LedgerKind.UNDO, -10, sourceKind = OwnerKind.HABIT, sourceId = 7),
        ), days, ::dayOf)
        assertEquals(50, paid.habits)
        assertEquals(0, paid.comeback)
    }

    @Test fun habitPaidLinesFloorPerSourceSoLinesSumToHeadline() {
        val monday = at(LocalDateTime.of(2026, 1, 5, 9, 0))
        val rows = listOf(
            row(monday, LedgerKind.EARN_HABIT, 30, sourceKind = OwnerKind.HABIT, sourceId = 1),
            row(monday, LedgerKind.UNDO, -60, sourceKind = OwnerKind.HABIT, sourceId = 1),
        )
        val paid = paidByWeek(rows, days, ::dayOf)
        val lines = habitPaidLines(rows, days, ::dayOf, mapOf(1L to 10L), mapOf(10L to "Run"))
        assertEquals(0, paid.habits)
        assertTrue(lines.isEmpty())
        assertEquals(0, (paid.habits - lines.sumOf { it.second }).coerceAtLeast(0))
    }

    @Test fun habitPaidLinesNetUndoPerSource() {
        val monday = at(LocalDateTime.of(2026, 1, 5, 9, 0))
        val rows = listOf(
            row(monday, LedgerKind.EARN_HABIT, 30, sourceKind = OwnerKind.HABIT, sourceId = 1),
            row(monday, LedgerKind.EARN_HABIT, 40, sourceKind = OwnerKind.HABIT, sourceId = 2),
            row(monday, LedgerKind.UNDO, -10, sourceKind = OwnerKind.HABIT, sourceId = 2),
            // Comeback-first undo attribution: undoing source 3's comeback must not drag its habit line.
            row(monday, LedgerKind.EARN_HABIT, 50, sourceKind = OwnerKind.HABIT, sourceId = 3),
            row(monday, LedgerKind.COMEBACK, 10, sourceKind = OwnerKind.HABIT, sourceId = 3),
            row(monday, LedgerKind.UNDO, -10, sourceKind = OwnerKind.HABIT, sourceId = 3),
        )
        val paid = paidByWeek(rows, days, ::dayOf)
        val lines = habitPaidLines(
            rows, days, ::dayOf,
            mapOf(1L to 10L, 2L to 11L, 3L to 12L),
            mapOf(10L to "Run", 11L to "Read", 12L to "Swim"),
        )
        assertEquals(mapOf("Run" to 30, "Read" to 30, "Swim" to 50), lines.toMap())
        assertEquals(listOf(50, 30, 30), lines.map { it.second })
        assertEquals(0, (paid.habits - lines.sumOf { it.second }).coerceAtLeast(0))
        assertEquals(paid.habits, lines.sumOf { it.second })
    }

    @Test fun habitPaidLinesLedgerOnlySourceGoesToDeletedRemainder() {
        val monday = at(LocalDateTime.of(2026, 1, 5, 9, 0))
        val rows = listOf(
            row(monday, LedgerKind.EARN_HABIT, 25, sourceKind = OwnerKind.HABIT, sourceId = 999),
        )
        val paid = paidByWeek(rows, days, ::dayOf)
        val lines = habitPaidLines(rows, days, ::dayOf, emptyMap(), emptyMap())
        val deleted = (paid.habits - lines.sumOf { it.second }).coerceAtLeast(0)
        assertEquals(25, paid.habits)
        assertTrue(lines.isEmpty())
        assertEquals(25, deleted)
        assertEquals(paid.habits, lines.sumOf { it.second } + deleted)
    }

    /** Locale of the thousands grouping in the full string: a fig tree and a fig leaf. */
    @Test fun paidByWeekKeepsTheBorrowedAdvanceOutOfEarned() {
        val monday = at(LocalDateTime.of(2026, 1, 5, 9, 0))
        val rows = listOf(row(monday, LedgerKind.BORROW, -30, sourceKind = OwnerKind.HABIT, sourceId = 7))
        val paid = paidByWeek(rows, days, ::dayOf)
        assertEquals(30, paid.borrowed)
        // The exclusion the Paid-by hint now explains: an advance is owed, not earned.
        assertEquals(0, earnedHeadline(paid))
        // A repayment row (positive) is not an advance and must not shrink it.
        assertEquals(30, paidByWeek(rows + row(monday, LedgerKind.BORROW, 10), days, ::dayOf).borrowed)
    }

    @Test fun paidTopIncludesBorrowed() {
        // A 600-min advance beside a 10-min habit line: the scale is the top component, so the
        // borrowed bar is not pinned to full width against a scale that ignores it.
        assertEquals(600, paidTop(maxHabitLine = 10, deleted = 0, tasks = 0, comeback = 0, lump = 0, borrowed = 600))
        assertEquals(10, paidTop(maxHabitLine = 10, deleted = 0, tasks = 0, comeback = 0, lump = 0, borrowed = 0))
        // Never zero: a bar scale of 0 would divide by nothing.
        assertEquals(1, paidTop(0, 0, 0, 0, 0, 0))
    }

    @Test fun weekCopyFollowsTheNetsAndTheBars() {
        // Extends the cross-day construction above (Correction 9) instead of restating the rows:
        // Mon earn 10 / Tue UNDO -10 leaves a visible Monday bar under a zero headline.
        val rows = listOf(
            row(at(LocalDateTime.of(2026, 1, 5, 9, 0)), LedgerKind.EARN_HABIT, 10, sourceKind = OwnerKind.HABIT, sourceId = 7),
            row(at(LocalDateTime.of(2026, 1, 6, 9, 0)), LedgerKind.UNDO, -10, sourceKind = OwnerKind.HABIT, sourceId = 7),
        )
        val earned = earnedHeadline(paidByWeek(rows, days, ::dayOf))
        val earnedByDay = earnedByDay(rows, days, ::dayOf)
        val spentByDay = spentByDay(rows, days, ::dayOf)
        assertEquals(0, earned)
        assertEquals(10, earnedByDay[weekStart.toEpochDay()])
        // The bars are not empty, so neither is the copy: "no minutes" under a bar would be a lie.
        assertFalse(showWeekEmpty(earned, 0, 0, earnedByDay, spentByDay))
        assertTrue(showWeekNetsZero(earned, 0, 0, earnedByDay, spentByDay))
        // A week with nothing at all gets the plain empty line, never both.
        val empty = days.associate { it.toEpochDay() to 0 }
        assertTrue(showWeekEmpty(0, 0, 0, empty, empty))
        assertFalse(showWeekNetsZero(0, 0, 0, empty, empty))
        // Borrowed-only: no bars and nothing earned, but the owed row below explains it.
        assertFalse(showWeekEmpty(0, 0, 30, empty, empty))
        assertFalse(showWeekNetsZero(0, 0, 30, empty, empty))
    }

    @Test fun headlineSpForShrinksWithGlyphCount() {
        assertEquals(20, headlineSpFor(""))
        assertEquals(20, headlineSpFor("5 min"))
        assertEquals(18, headlineSpFor("16 h 40 min")) // 11 glyphs: 158dp column at fs1.3
        assertEquals(16, headlineSpFor("166 h 40 min")) // 12 glyphs
        assertEquals(12, headlineSpFor("12345678901234567890")) // 20 chars, floored at 12sp
    }

    @Test fun showWeekBarsDivergeTrueOnCrossDayNet() {
        // Mon spend 60 / Tue refund 59: the window headline nets to 1, the floored bars sum to 60.
        val rows = listOf(
            row(at(LocalDateTime.of(2026, 1, 5, 9, 0)), LedgerKind.SPEND, -60),
            row(at(LocalDateTime.of(2026, 1, 6, 9, 0)), LedgerKind.ADJUST, 59),
        )
        val spent = spentNet(rows, days, ::dayOf)
        assertEquals(1, spent)
        assertEquals(60, spentByDay(rows, days, ::dayOf).values.sum())
        assertTrue(showWeekBarsDiverge(0, spent, earnedByDay(rows, days, ::dayOf), spentByDay(rows, days, ::dayOf)))
    }

    @Test fun showWeekBarsDivergeFalseWhenBarsMatchHeadline() {
        val earnedMap = days.associate { it.toEpochDay() to if (it == weekStart) 30 else 0 }
        val spentMap = days.associate { it.toEpochDay() to if (it == weekStart.plusDays(1)) 40 else 0 }
        assertFalse(showWeekBarsDiverge(30, 40, earnedMap, spentMap))
    }

    @Test fun showWeekBarsDivergeFalseBelowTwoMinutes() {
        val earnedMap = days.associate { it.toEpochDay() to if (it == weekStart) 29 else 0 }
        val empty = days.associate { it.toEpochDay() to 0 }
        // A 1-minute gap is floor noise, not a divergence worth a line of copy.
        assertFalse(showWeekBarsDiverge(30, 0, earnedMap, empty))
    }

    @Test fun barNumeralsShrinkWithTheirLength() {
        assertEquals(12, barSpFor(""))
        assertEquals(12, barSpFor("5"))
        assertEquals(10, barSpFor("60"))
        assertEquals(8, barSpFor("600"))
        assertEquals(8, barSpFor("1440"))
    }

    @Test fun checkInsBucketByWhenTheyWereRecorded() {
        val recorded = CheckInEntity(
            habitId = 1, epochDay = weekStart.minusDays(1).toEpochDay(),
            at = at(LocalDateTime.of(2026, 1, 5, 9, 0)), minutesEarned = 10,
        )
        // A yesterday-backfill carries Sunday's epochDay but Monday's `at`, like Paid-by buckets it.
        assertEquals(1, checkInsByDay(listOf(recorded), days, ::dayOf)[weekStart.toEpochDay()])
        // Sunday is outside the seven days: the key is absent, not a stale count.
        assertNull(checkInsByDay(listOf(recorded), days, ::dayOf)[weekStart.minusDays(1).toEpochDay()])
        // A row recorded before the window is out of it entirely.
        assertEquals(
            days.associate { it.toEpochDay() to 0 },
            checkInsByDay(listOf(recorded.copy(at = at(LocalDateTime.of(2026, 1, 4, 9, 0)))), days, ::dayOf),
        )
    }

    @Test fun perSourceNetsKeepComebackUndoOffTheHabitLine() {
        val monday = at(LocalDateTime.of(2026, 1, 5, 9, 0))
        val rows = listOf(
            row(monday, LedgerKind.EARN_HABIT, 50, sourceKind = OwnerKind.HABIT, sourceId = 7),
            row(monday, LedgerKind.COMEBACK, 10, sourceKind = OwnerKind.HABIT, sourceId = 7),
            row(monday, LedgerKind.UNDO, -10, sourceKind = OwnerKind.HABIT, sourceId = 7),
        )
        // The one attribution both week figures now read: undo takes the comeback first.
        assertEquals(listOf(SourceNet(7, 50, 0)), perSourceNets(rows, days, ::dayOf))
        assertTrue(perSourceNets(listOf(rows.first().copy(at = at(LocalDateTime.of(2026, 1, 4, 9, 0)))), days, ::dayOf).isEmpty())
    }

    @Test fun exceptionsResIsZeroOnlyWhenBothAreZero() {
        assertEquals(0, exceptionsRes(0, 0))
        assertEquals(2, exceptionsRes(2, 0))
        assertEquals(3, exceptionsRes(0, 3))
        assertEquals(5, exceptionsRes(2, 3))
    }

    @Test fun shareTextCarriesSelfReportedLabelAndAllFigures() {
        val label = Str.get(R.string.stats_share_self_reported)
        val text = shareWeekText(
            label,
            Str.get(R.string.stats_earned) to 111,
            Str.get(R.string.stats_spent) to 222,
            Str.get(R.string.stats_share_expired) to 33,
            Str.get(R.string.stats_paid_borrowed) to 44,
            Str.get(R.string.stats_paid_comeback) to 55,
            Str.get(R.string.stats_share_all_done) to 7,
            Str.get(R.string.stats_share_vacation) to 2,
            Str.get(R.string.stats_row_check_ins) to 21,
            Str.get(R.string.stats_row_tasks) to 9,
        )
        assertTrue(text.startsWith(label))
        listOf(111, 222, 33, 44, 55, 7, 2, 21, 9).forEach { v ->
            assertTrue("missing figure $v in:\n$text", text.contains("$v"))
        }
        assertTrue(text.contains("${Str.get(R.string.stats_earned)}: 111 min"))
        assertTrue(text.contains("${Str.get(R.string.stats_share_all_done)}: 7"))
        // The weekly check-in and task counts on screen must travel with the shared figures.
        assertTrue(text.contains("${Str.get(R.string.stats_row_check_ins)}: 21"))
        assertTrue(text.contains("${Str.get(R.string.stats_row_tasks)}: 9"))
    }
}
