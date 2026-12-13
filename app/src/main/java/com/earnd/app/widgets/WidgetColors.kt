package com.earnd.app.widgets

import androidx.compose.ui.graphics.Color
import androidx.glance.color.ColorProvider
import kotlin.math.pow

/** Day/night colors shared by the Earnd widgets: graphite and paper, amber for earned, red for locked. */
internal object WidgetColors {
    val surface = ColorProvider(day = Color(0xFFF2EFE8), night = Color(0xFF121110))
    val onSurface = ColorProvider(day = Color(0xFF121110), night = Color(0xFFE9E4DA))
    val muted = ColorProvider(day = Color(0xFF5C564C), night = Color(0xFFA39C8F))
    val primary = ColorProvider(day = Color(0xFF855C00), night = Color(0xFFFFB000))

    /** Text on a habit fill: black/white cross at luminance 0.179 guarantees contrast >= 4.58:1 on any fill. */
    fun onFillPick(argb: Int): Color {
        fun lin(c: Int): Double {
            val s = c / 255.0
            return if (s <= 0.04045) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
        }
        val l = 0.2126 * lin((argb shr 16) and 0xFF) + 0.7152 * lin((argb shr 8) and 0xFF) + 0.0722 * lin(argb and 0xFF)
        return if (l > 0.179) Color.Black else Color.White
    }

    /** Same pick day and night: preset fills render identically at night, so the text must contrast the fill, not the surface. */
    fun onFill(argb: Int): androidx.glance.unit.ColorProvider {
        val pick = onFillPick(argb)
        return ColorProvider(day = pick, night = pick)
    }
    val onPrimary = ColorProvider(day = Color(0xFFFFFFFF), night = Color(0xFF121110))
    val accent = ColorProvider(day = Color(0xFFC9281C), night = Color(0xFFFF4A3D))
    val locked = accent
    val bedtime = ColorProvider(day = Color(0xFFFFFFFF), night = Color(0xFF1D1B18))
    val onBedtime = onSurface
    val tile = ColorProvider(day = Color(0xFFFFFFFF), night = Color(0xFF1D1B18))
}
