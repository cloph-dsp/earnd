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

    @Test fun lineKeepsEveryPartWhenItFits() {
        val parts = listOf(BalanceWidgetPart.Minutes(34), BalanceWidgetPart.Reserve(12))
        assertEquals("34 min · 12 min in reserve", balanceWidgetLine(parts) { render(it) })
    }

    @Test fun lineDropsExpiryWhenItWouldNotFitTwoLines() {
        // 226dp interior, 15sp mono at fs1.3: 38 glyphs over two lines. The expiry part is what
        // goes, so the figure and purse stay readable.
        val parts = balanceWidgetParts(minutes = 34, reserve = 12, expiring = 9, expiryLabel = "00:00")
        assertEquals("34 min · 12 min in reserve", balanceWidgetLine(parts) { render(it) })
    }

    private fun render(part: BalanceWidgetPart): String = when (part) {
        is BalanceWidgetPart.Minutes -> "${part.minutes} min"
        is BalanceWidgetPart.Reserve -> "${part.minutes} min in reserve"
        is BalanceWidgetPart.Expiring -> "${part.minutes} min expires ${part.atLabel}"
    }
}
