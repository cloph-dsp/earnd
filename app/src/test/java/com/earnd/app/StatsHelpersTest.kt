package com.earnd.app

import com.earnd.app.data.Settings
import com.earnd.app.data.entity.LedgerEntryEntity
import com.earnd.app.data.entity.LedgerKind
import com.earnd.app.data.entity.ResetPeriod
import com.earnd.app.i18n.Str
import com.earnd.app.i18n.TestStr
import com.earnd.app.ui.stats.earnedByDay
import com.earnd.app.ui.stats.exceptionsRes
import com.earnd.app.ui.stats.expiredUnused
import com.earnd.app.ui.stats.shareWeekText
import com.earnd.app.ui.stats.statsSince
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset

class StatsHelpersTest {
    @Before fun strings() = TestStr.install()

    private val weekStart = LocalDate.of(2026, 1, 5) // a Monday
    private val days = (0..6).map { weekStart.plusDays(it.toLong()) }
    private fun dayOf(at: Long): LocalDate = Instant.ofEpochMilli(at).atZone(ZoneOffset.UTC).toLocalDate()
    private fun at(t: LocalDateTime): Long = utc(t)
    private fun row(at: Long, kind: LedgerKind, minutes: Int, expiresAt: Long? = null, remaining: Int = 0) =
        LedgerEntryEntity(at = at, kind = kind, minutes = minutes, periodKey = 0, expiresAt = expiresAt, remaining = remaining)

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

    @Test fun statsSinceIsWeekStartMinusLookbackOnlyWhenRolling() {
        val start = 1_000_000_000L
        assertEquals(start - 24 * 3_600_000L, statsSince(start, Settings(rollingExpiryHours = 24)))
        assertEquals(start, statsSince(start, Settings(resetPeriod = ResetPeriod.WEEKLY)))
        assertEquals(start - 336 * 3_600_000L, statsSince(start, Settings(rollingExpiryHours = 336)))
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
