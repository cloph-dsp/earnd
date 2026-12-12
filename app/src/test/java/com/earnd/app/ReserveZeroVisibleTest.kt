package com.earnd.app

import com.earnd.app.ui.home.reserveZeroVisible
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReserveZeroVisibleTest {
    @Test fun rollingZeroReserveZeroEarnedShows() = assertTrue(reserveZeroVisible(rolling = true, reserveMin = 0, earned7 = 0))

    @Test fun nonzeroReserveHides() = assertFalse(reserveZeroVisible(rolling = true, reserveMin = 1, earned7 = 0))

    @Test fun nonzeroEarnedHides() = assertFalse(reserveZeroVisible(rolling = true, reserveMin = 0, earned7 = 1))

    @Test fun nonRollingHides() = assertFalse(reserveZeroVisible(rolling = false, reserveMin = 0, earned7 = 0))

    @Test fun negativeWeekShows() = assertTrue(reserveZeroVisible(rolling = true, reserveMin = 0, earned7 = -30))
}
