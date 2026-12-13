package com.earnd.app.ui.tasks

import org.junit.Assert.assertEquals
import org.junit.Test

/** The row figure must promise only what completion will still pay (D4). */
class TaskRowMathTest {
    @Test fun remainingIsGrossWhenNothingPaid() = assertEquals(600, remainingPayable(600, 0))
    @Test fun remainingDropsFocusPay() = assertEquals(350, remainingPayable(600, 250))
    @Test fun remainingZeroWhenFullyPaid() = assertEquals(0, remainingPayable(600, 600))
    @Test fun remainingFloorsAtZeroWhenOverpaid() = assertEquals(0, remainingPayable(600, 900))
    @Test fun remainingZeroWithoutReward() = assertEquals(0, remainingPayable(null, 50))
    @Test fun remainingZeroForZeroReward() = assertEquals(0, remainingPayable(0, 0))
    @Test fun paidReportsNetFocusPay() = assertEquals(250, paidSoFar(600, 250))
    @Test fun paidZeroWhenNothingPaid() = assertEquals(0, paidSoFar(600, 0))
    @Test fun paidZeroWithoutReward() = assertEquals(0, paidSoFar(null, 250))
    @Test fun paidCappedAtRewardWhenOverpaid() = assertEquals(600, paidSoFar(600, 900))
    @Test fun paidCappedWhenRewardEditedBelowPaid() = assertEquals(250, paidSoFar(250, 600))
    @Test fun paidZeroForZeroRewardEvenWhenOverpaid() = assertEquals(0, paidSoFar(0, 900))
}
