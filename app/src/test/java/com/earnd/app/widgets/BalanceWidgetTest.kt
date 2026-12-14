package com.earnd.app.widgets

import org.junit.Assert.assertEquals
import org.junit.Test

class BalanceWidgetTest {
    @Test fun minutesOnlyWhenNothingElseApplies() {
        assertEquals(
            listOf(BalanceWidgetPart.Minutes(34)),
            balanceWidgetParts(minutes = 34, reserve = 0, expiring = 0, expiryLabel = null),
        )
    }

    @Test fun reserveAndExpiryJoinAfterMinutes() {
        assertEquals(
            listOf(
                BalanceWidgetPart.Minutes(34),
                BalanceWidgetPart.Reserve(12),
                BalanceWidgetPart.Expiring(9, "00:00"),
            ),
            balanceWidgetParts(minutes = 34, reserve = 12, expiring = 9, expiryLabel = "00:00"),
        )
    }

    @Test fun expiryNeedsBothMinutesAndALabel() {
        assertEquals(
            listOf(BalanceWidgetPart.Minutes(5)),
            balanceWidgetParts(minutes = 5, reserve = 0, expiring = 9, expiryLabel = null),
        )
        assertEquals(
            listOf(BalanceWidgetPart.Minutes(5)),
            balanceWidgetParts(minutes = 5, reserve = 0, expiring = 0, expiryLabel = "00:00"),
        )
    }
}
