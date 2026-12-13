package com.earnd.app.widgets

import androidx.compose.ui.graphics.toArgb
import androidx.glance.color.DayNightColorProvider
import com.earnd.app.ui.habits.HabitLook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

/** Widget text must stay readable on every habit fill (day) and the day primary on its surface. */
class WidgetColorsTest {
    private fun lin(c: Int): Double {
        val s = c / 255.0
        return if (s <= 0.04045) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
    }

    private fun luminance(argb: Int): Double =
        0.2126 * lin((argb ushr 16) and 0xFF) + 0.7152 * lin((argb ushr 8) and 0xFF) + 0.0722 * lin(argb and 0xFF)

    private fun contrast(a: Int, b: Int): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }

    private fun day(provider: androidx.glance.unit.ColorProvider): Int =
        (provider as DayNightColorProvider).day.toArgb()

    @Test
    fun onFillIsReadableOnEveryHabitPreset() {
        assertEquals(8, HabitLook.colors.size)
        for (fill in HabitLook.colors) {
            val ratio = contrast(day(WidgetColors.onFill(fill)), fill)
            assertTrue("fill=%08X ratio=%.2f".format(fill, ratio), ratio >= 4.5)
        }
    }

    @Test
    fun dayPrimaryIsReadableOnSurface() {
        val ratio = contrast(day(WidgetColors.primary), day(WidgetColors.surface))
        assertTrue("primary ratio=%.2f".format(ratio), ratio >= 4.5)
    }
}
