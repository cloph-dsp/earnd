package com.earnd.app.ui

import com.earnd.app.R
import com.earnd.app.data.Settings
import com.earnd.app.data.entity.ThemeMode
import com.earnd.app.ui.settings.SettingsChanges
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

class SettingsFormatTest {
    private val lisbon = ZoneId.of("Europe/Lisbon")
    private val today = LocalDate.of(2026, 3, 4)

    private fun atMs(date: LocalDate, hour: Int, minute: Int, zone: ZoneId = lisbon): Long =
        LocalDateTime.of(date, java.time.LocalTime.of(hour, minute)).atZone(zone).toInstant().toEpochMilli()

    @Test fun bannerOffsetTodayIsZero() =
        assertEquals(0L, SettingsChanges.bannerDayOffset(atMs(today, 23, 59), today, lisbon))

    @Test fun bannerOffsetTomorrowIsOne() =
        assertEquals(1L, SettingsChanges.bannerDayOffset(atMs(today.plusDays(1), 9, 0), today, lisbon))

    @Test fun bannerOffsetTenDaysOutIsTen() =
        assertEquals(10L, SettingsChanges.bannerDayOffset(atMs(today.plusDays(10), 9, 0), today, lisbon))

    @Test fun bannerOffsetJustAfterMidnightCountsTheLocalDay() {
        val auckland = ZoneId.of("Pacific/Auckland")
        // 00:01 local on the 5th in Auckland is still the 4th in UTC: a UTC-date calc would say 0.
        assertEquals(1L, SettingsChanges.bannerDayOffset(atMs(today.plusDays(1), 0, 1, auckland), today, auckland))
        assertEquals(1L, SettingsChanges.bannerDayOffset(atMs(today.plusDays(1), 0, 1), today, lisbon))
        assertEquals(0L, SettingsChanges.bannerDayOffset(atMs(today, 23, 59), today, lisbon))
    }

    @Test fun weakeningKeysBedtimeOnlyNamesJustThatField() {
        val old = Settings(bedtimeEnabled = true, bedtimeStartMin = 23 * 60, bedtimeEndMin = 7 * 60)
        val loosened = old.copy(bedtimeStartMin = 23 * 60 + 30)
        assertEquals(listOf("bedtimeStartMin"), SettingsChanges.weakeningKeys(old, loosened))
    }

    @Test fun weakeningKeysNoOpIsEmpty() {
        assertEquals(emptyList<String>(), SettingsChanges.weakeningKeys(Settings(), Settings()))
        val s = Settings(bedtimeEnabled = true)
        assertEquals(emptyList<String>(), SettingsChanges.weakeningKeys(s, s.copy()))
    }

    @Test fun weakeningKeysDropsUnlabelledChanges() =
        assertEquals(emptyList<String>(), SettingsChanges.weakeningKeys(Settings(themeMode = ThemeMode.LIGHT), Settings(themeMode = ThemeMode.DARK)))

    private val fakeLabel: (Int) -> String = { res ->
        when (res) {
            R.string.settings_blocking_hard_mode -> "L-hardMode"
            R.string.settings_blocking_lock_leisure -> "L-blockingEnabled"
            else -> "L-other"
        }
    }

    @Test fun namedKeysEmptyIsBlank() =
        assertEquals("", SettingsChanges.namedKeys(emptyList(), fakeLabel))

    @Test fun namedKeysUnlabelledIsBlank() =
        assertEquals("", SettingsChanges.namedKeys(listOf("themeMode"), fakeLabel))

    @Test fun namedKeysOneKeyNamesIt() =
        assertEquals("L-hardMode", SettingsChanges.namedKeys(listOf("hardMode"), fakeLabel))

    @Test fun namedKeysTwoKeysJoinInOrder() =
        assertEquals("L-hardMode, L-blockingEnabled", SettingsChanges.namedKeys(listOf("hardMode", "blockingEnabled"), fakeLabel))

    @Test fun namedKeysFourKeysAddsOverflowCount() =
        assertEquals(
            "L-hardMode, L-blockingEnabled, +2",
            SettingsChanges.namedKeys(listOf("hardMode", "blockingEnabled", "allDoneUnlock", "resetPeriod"), fakeLabel),
        )

    @Test fun namedKeysCountsOnlyLabelledForOverflow() =
        assertEquals("L-hardMode, L-blockingEnabled, +1", SettingsChanges.namedKeys(listOf("hardMode", "themeMode", "blockingEnabled", "allDoneUnlock"), fakeLabel))
}
