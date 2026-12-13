package com.earnd.app.widgets

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.glance.color.DayNightColorProvider
import com.earnd.app.ui.habits.HabitLook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

/** Widget text must stay readable on every habit fill in both themes, and the day primary on its surface. */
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

    private fun night(provider: androidx.glance.unit.ColorProvider): Int =
        (provider as DayNightColorProvider).night.toArgb()

    @Test
    fun onFillIsReadableOnEveryHabitPreset() {
        assertEquals(8, HabitLook.colors.size)
        for (fill in HabitLook.colors) {
            val ratio = contrast(day(WidgetColors.onFill(fill)), fill)
            assertTrue("fill=%08X ratio=%.2f".format(fill, ratio), ratio >= 4.5)
        }
    }

    @Test
    fun onFillPickCrossesAtTheAuditPresetsAndExtremes() {
        assertEquals(Color.Black, WidgetColors.onFillPick(0xFFB5651D.toInt()))
        assertEquals(Color.White, WidgetColors.onFillPick(0xFF7A7368.toInt()))
        assertEquals(Color.Black, WidgetColors.onFillPick(0xFFFFFFFF.toInt()))
        assertEquals(Color.White, WidgetColors.onFillPick(0xFF000000.toInt()))
    }

    @Test
    fun onFillPickIsTheBlackWhiteCrossForEveryPreset() {
        assertEquals(8, HabitLook.colors.size)
        for (fill in HabitLook.colors) {
            val expected = if (fill == 0xFF7A7368.toInt()) Color.White else Color.Black
            assertEquals("fill=%08X".format(fill), expected, WidgetColors.onFillPick(fill))
        }
    }

    @Test
    fun onFillIsReadableDayAndNightOnPresetsAndCustomFills() {
        val fills = HabitLook.colors + listOf(
            0xFFFFFFFF.toInt(), 0xFF000000.toInt(), // extremes
            0xFF111111.toInt(), 0xFFEEEEEE.toInt(), // custom dark / light user colours
        )
        for (fill in fills) {
            val provider = WidgetColors.onFill(fill)
            assertEquals("fill=%08X day/night differ".format(fill), day(provider), night(provider))
            assertEquals("fill=%08X".format(fill), WidgetColors.onFillPick(fill).toArgb(), day(provider))
            val dayRatio = contrast(day(provider), fill)
            val nightRatio = contrast(night(provider), fill)
            assertTrue("fill=%08X day ratio=%.2f".format(fill, dayRatio), dayRatio >= 4.5)
            assertTrue("fill=%08X night ratio=%.2f".format(fill, nightRatio), nightRatio >= 4.5)
        }
    }

    @Test
    fun dayPrimaryIsReadableOnSurface() {
        val ratio = contrast(day(WidgetColors.primary), day(WidgetColors.surface))
        assertTrue("primary ratio=%.2f".format(ratio), ratio >= 4.5)
    }
}
