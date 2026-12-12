package com.earnd.app.widgets

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure widget rules: what a tap means and how a name is cut to fit a Glance Text. */
class WidgetHabitRulesTest {
    private fun state(
        name: String = "Run",
        due: Boolean = true,
        done: Int = 0,
        required: Int = 1,
        photo: Boolean = false,
        quantity: Boolean = false,
        choice: Boolean = false,
    ) = WidgetHabit.State(
        id = 1L,
        name = name,
        colorArgb = 0,
        done = done,
        required = required,
        photo = photo,
        quantity = quantity,
        choice = choice,
        due = due,
    )

    @Test
    fun restDayOpensTodayEvenWhenCompleteOrPhoto() {
        assertEquals(WidgetHabit.Tap.HOME, WidgetHabit.tapOf(state(due = false, photo = true)))
        assertEquals(WidgetHabit.Tap.HOME, WidgetHabit.tapOf(state(due = false, done = 1)))
    }

    @Test
    fun completeWithChoiceOrQuantityOpensToday() {
        assertEquals(WidgetHabit.Tap.HOME, WidgetHabit.tapOf(state(done = 1, choice = true)))
        assertEquals(WidgetHabit.Tap.HOME, WidgetHabit.tapOf(state(done = 1, quantity = true)))
    }

    @Test
    fun photoOrChoiceOpensAppCheckIn() {
        assertEquals(WidgetHabit.Tap.APP_CHECKIN, WidgetHabit.tapOf(state(photo = true)))
        assertEquals(WidgetHabit.Tap.APP_CHECKIN, WidgetHabit.tapOf(state(choice = true)))
        assertEquals(WidgetHabit.Tap.APP_CHECKIN, WidgetHabit.tapOf(state(quantity = true)))
    }

    @Test
    fun plainDueHabitChecksInInPlace() {
        assertEquals(WidgetHabit.Tap.WIDGET_CHECKIN, WidgetHabit.tapOf(state(done = 0)))
        assertEquals(WidgetHabit.Tap.WIDGET_CHECKIN, WidgetHabit.tapOf(state(done = 1, required = 2)))
    }

    @Test
    fun fitNameKeepsShortNames() {
        assertEquals("Run", WidgetHabit.fitName("Run", 10))
    }

    @Test
    fun fitNameKeepsExactlyTheBudget() {
        assertEquals("1234567890", WidgetHabit.fitName("1234567890", 10))
    }

    @Test
    fun fitNameCutsLongNamesWithEllipsis() {
        val out = WidgetHabit.fitName("Méditation matinale", 10)
        assertTrue(out.length <= 10)
        assertTrue(out.endsWith("\u2026"))
        assertFalse(out.dropLast(1).endsWith(" "))
    }

    @Test
    fun fitNameTrimsTheTrailingSpaceBeforeTheEllipsis() {
        assertEquals("ab\u2026", WidgetHabit.fitName("ab cd", 3))
    }
}
