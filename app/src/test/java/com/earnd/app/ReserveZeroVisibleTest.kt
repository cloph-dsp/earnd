package com.earnd.app

import com.earnd.app.ui.home.reserveZeroVisible
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReserveZeroVisibleTest {
    @Test fun emptyReserveAfterADeadWeekShows() = assertTrue(reserveZeroVisible(reserveMin = 0, earned7 = 0))

    @Test fun nonzeroReserveHides() = assertFalse(reserveZeroVisible(reserveMin = 1, earned7 = 0))

    @Test fun nonzeroEarnedHides() = assertFalse(reserveZeroVisible(reserveMin = 0, earned7 = 1))

    @Test fun negativeWeekShows() = assertTrue(reserveZeroVisible(reserveMin = 0, earned7 = -30))
}
