package com.earnd.app.widgets

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
        qtyDone: Double = 0.0,
        targetQuantity: Double? = null,
        unit: String? = null,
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
        qtyDone = qtyDone,
        targetQuantity = targetQuantity,
        unit = unit,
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
    fun fitNameNeverSplitsAnEmojiSurrogatePair() {
        // "🎁 x": the pair costs 2 of the 4 budgeted units, the space trims away.
        assertEquals("\uD83C\uDF81\u2026", WidgetHabit.fitName("\uD83C\uDF81 compensacao", 4))
        // A cut landing mid-pair drops the dangling half.
        assertEquals("ab\u2026", WidgetHabit.fitName("ab\uD83C\uDF81cd", 4))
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
    fun qtyFigure900of1000ml() {
        val s = state(quantity = true, qtyDone = 900.0, targetQuantity = 1000.0, unit = "ml")
        assertEquals("900/1000 ml", WidgetHabit.qtyFigure(s))
    }

    @Test
    fun qtyFigureCompleteCheck() {
        val s = state(done = 1, quantity = true, qtyDone = 1000.0, targetQuantity = 1000.0, unit = "ml")
        assertEquals("1000/1000 ml \u2713", WidgetHabit.qtyFigure(s))
    }

    @Test
    fun qtyFigureNullWhenCounted() {
        assertNull(WidgetHabit.qtyFigure(state(quantity = false, targetQuantity = 1000.0, unit = "ml")))
        assertNull(WidgetHabit.qtyFigure(state(quantity = true, targetQuantity = null, unit = "ml")))
    }

    @Test
    fun qtyFigureUnitlessTrimmed() {
        val noUnit = state(quantity = true, qtyDone = 900.0, targetQuantity = 1000.0, unit = null)
        assertEquals("900/1000", WidgetHabit.qtyFigure(noUnit))
        val blankUnit = state(quantity = true, qtyDone = 900.0, targetQuantity = 1000.0, unit = " ")
        assertEquals("900/1000", WidgetHabit.qtyFigure(blankUnit))
        val paddedUnit = state(quantity = true, qtyDone = 900.0, targetQuantity = 1000.0, unit = " ml ")
        assertEquals("900/1000 ml", WidgetHabit.qtyFigure(paddedUnit))
    }

    @Test
    fun progressQuantityFraction() {
        val s = state(quantity = true, qtyDone = 900.0, targetQuantity = 1000.0, unit = "ml")
        assertEquals(0.9f, WidgetHabit.progress(s))
        assertEquals(0.25f, WidgetHabit.progress(state(done = 1, required = 4)))
    }

    @Test
    fun stripNameCharsKeepsAFloorOfFour() {
        assertEquals(4, WidgetHabit.stripNameChars(40f, 4, compact = true))
    }

    @Test
    fun stripNameCharsRawReportsUnderFourSoACompactCellDropsTheName() {
        // 4x1 strip at fs1.3: ~3 name characters left after the count, which is not a name but a
        // glyph; the cell hides the name rather than rendering "1/3 B…".
        assertTrue(WidgetHabit.stripNameCharsRaw(304f, 4, compact = true, fontScale = 1.3f) < 4)
        // The same strip at fs1 still has room, so the name is drawn.
        assertTrue(WidgetHabit.stripNameCharsRaw(304f, 4, compact = true) >= 4)
    }
}
