package com.earnd.app.ui.home

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BankCardModeTest {
    @Test fun allDoneInWindowShowsLineAndButtonOnly() {
        val m = bankCardMode(allDone = true, allDoneUnlock = true, windowOpen = true)
        assertTrue(m.line)
        assertTrue(m.button)
        assertFalse(m.spend)
    }

    @Test fun allDoneClosedWindowShowsLineAndSpend() {
        val m = bankCardMode(allDone = true, allDoneUnlock = true, windowOpen = false)
        assertTrue(m.line)
        assertFalse(m.button)
        assertTrue(m.spend)
    }

    @Test fun boughtWindowKeepsButtonWithoutLine() {
        val m = bankCardMode(allDone = false, allDoneUnlock = true, windowOpen = true)
        assertFalse(m.line)
        assertTrue(m.button)
        assertFalse(m.spend)
    }

    @Test fun neitherDoneNorOpenShowsSpendOnly() {
        val m = bankCardMode(allDone = false, allDoneUnlock = true, windowOpen = false)
        assertFalse(m.line)
        assertFalse(m.button)
        assertTrue(m.spend)
    }

    @Test fun unknownWindowSuppressesSpendNotTheLine() {
        val m = bankCardMode(allDone = true, allDoneUnlock = true, windowOpen = false, windowKnown = false)
        assertTrue(m.line)
        assertFalse(m.button)
        assertFalse(m.spend)
    }

    @Test fun unlockOffNeverShowsTheButton() {
        val m = bankCardMode(allDone = true, allDoneUnlock = false, windowOpen = true)
        assertFalse(m.line)
        assertFalse(m.button)
        assertTrue(m.spend)
    }
}
