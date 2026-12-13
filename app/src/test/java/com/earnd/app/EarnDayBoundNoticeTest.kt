package com.earnd.app

import com.earnd.app.ui.home.dayBoundNotice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The one-off day-bound transition leaves one "salvage:excess" line; the Home snackbar reads it once. */
class EarnDayBoundNoticeTest {
    @Test fun parsesWhatTheTransitionKeptAndWasted() {
        assertEquals(20 to 40, dayBoundNotice("20:40"))
        // Nothing kept is nothing to announce, whatever expired.
        assertNull(dayBoundNotice("0:40"))
        assertNull(dayBoundNotice("0:0"))
    }

    @Test fun ignoresAMissingOrMalformedLine() {
        assertNull(dayBoundNotice(null))
        assertNull(dayBoundNotice(""))
        assertNull(dayBoundNotice("20"))
        assertNull(dayBoundNotice("20:40:5"))
        assertNull(dayBoundNotice("twenty:40"))
        assertNull(dayBoundNotice("20:forty"))
    }

    @Test fun keepsTheStoredSalvageFigureAsItIs() {
        // The salvage cap can be a stored 30, so the copy prints the actual number, never a 20 limit.
        assertEquals(30 to 0, dayBoundNotice("30:0"))
    }
}
