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
        overTarget: Boolean = true,
        choice: Boolean = false,
    ) = WidgetHabit.State(
        id = 1L,
        name = name,
        colorArgb = 0,
        done = done,
        required = required,
        photo = photo,
        quantity = quantity,
        overTarget = overTarget,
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
    fun completeCountedOverTargetOffOpensToday() {
        assertEquals(WidgetHabit.Tap.HOME, WidgetHabit.tapOf(state(done = 1, overTarget = false)))
    }

    @Test
    fun completeCountedOverTargetOnChecksInInPlaceForOverflow() {
        assertEquals(WidgetHabit.Tap.WIDGET_CHECKIN, WidgetHabit.tapOf(state(done = 1, overTarget = true)))
    }

    @Test
    fun completePhotoOpensTodayInsteadOfReopeningCamera() {
        assertEquals(WidgetHabit.Tap.HOME, WidgetHabit.tapOf(state(done = 1, photo = true)))
    }

    @Test
    fun incompleteOverTargetOffChecksInInPlace() {
        assertEquals(WidgetHabit.Tap.WIDGET_CHECKIN, WidgetHabit.tapOf(state(done = 0, overTarget = false)))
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

    @Test
    fun stripNameCharsFitsAWideTwoColumnCell() {
        assertTrue(WidgetHabit.stripNameChars(304f, 2, compact = false) >= 18)
    }

    @Test
    fun stripNameCharsIsTightInFourCompactColumns() {
        val chars = WidgetHabit.stripNameChars(304f, 4, compact = true)
        assertTrue("expected 5..6, got $chars", chars in 5..6)
    }

    @Test
    fun stripNameCharsFallsAsColumnsGrow() {
        var prev = Int.MAX_VALUE
        for (cols in 1..6) {
            val chars = WidgetHabit.stripNameChars(304f, cols, compact = false)
            assertTrue("cols=$cols gave $chars, previous $prev", chars <= prev)
            prev = chars
        }
    }

    @Test
    fun stripNameCharsBudgetsForFontScale() {
        val normal = WidgetHabit.stripNameChars(304f, 2, compact = false)
        val large = WidgetHabit.stripNameChars(304f, 2, compact = false, fontScale = 1.3f)
        assertTrue("fontScale 1.3 gave $large, expected < $normal", large < normal)
        assertEquals(normal, WidgetHabit.stripNameChars(304f, 2, compact = false, fontScale = 1f))
        val compactNormal = WidgetHabit.stripNameChars(304f, 4, compact = true)
        val compactLarge = WidgetHabit.stripNameChars(304f, 4, compact = true, fontScale = 1.3f)
        assertTrue("compact fontScale 1.3 gave $compactLarge, expected <= $compactNormal", compactLarge <= compactNormal)
    }

    @Test
    fun stripNameCharsKeepsAFloorOfFour() {
        assertEquals(4, WidgetHabit.stripNameChars(40f, 4, compact = true))
    }
}
