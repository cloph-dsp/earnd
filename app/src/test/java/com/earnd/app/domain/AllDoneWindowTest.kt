package com.earnd.app.domain

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AllDoneWindowTest {
    private val since = 1_000_000L
    private val dayEnd = since + 10 * 60_000L
    private val farDayEnd = since + 120 * 60_000L

    @Test fun beforeCompletionIsClosed() = assertFalse(AllDoneWindow.open(since, since - 1, 60, farDayEnd))

    @Test fun atCompletionIsOpen() = assertTrue(AllDoneWindow.open(since, since, 60, farDayEnd))

    @Test fun closesAtTheCap() {
        assertTrue(AllDoneWindow.open(since, since + 59 * 60_000L, 60, farDayEnd))
        assertFalse(AllDoneWindow.open(since, since + 60 * 60_000L, 60, farDayEnd))
    }

    @Test fun midnightClosesBeforeTheCap() {
        assertTrue(AllDoneWindow.open(since, dayEnd - 1, 60, dayEnd))
        assertFalse(AllDoneWindow.open(since, dayEnd, 60, dayEnd))
    }

    @Test fun zeroCapNeverOpens() = assertFalse(AllDoneWindow.open(since, since, 0, dayEnd))

    @Test fun noCompletionNeverOpens() = assertFalse(AllDoneWindow.open(null, since, 60, dayEnd))
}
