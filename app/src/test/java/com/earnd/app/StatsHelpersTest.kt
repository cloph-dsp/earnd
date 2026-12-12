package com.earnd.app

import com.earnd.app.i18n.Str
import com.earnd.app.i18n.TestStr
import com.earnd.app.ui.stats.exceptionsRes
import com.earnd.app.ui.stats.shareWeekText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class StatsHelpersTest {
    @Before fun strings() = TestStr.install()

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
