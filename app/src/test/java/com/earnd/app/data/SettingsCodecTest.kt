package com.earnd.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.earnd.app.domain.DailyWindow

class SettingsCodecTest {
    @Test
    fun offDayRoundTripsAndExpiresByDate() {
        val s = Settings(offDayEpochDay = 20_000L)
        assertEquals(20_000L, SettingsCodec.decode(SettingsCodec.encode(s)).offDayEpochDay)
        assertTrue(s.onOffDay(20_000L))
        assertFalse(s.onOffDay(20_001L))
        assertNull(SettingsCodec.decode(SettingsCodec.encode(Settings())).offDayEpochDay)
    }

    @Test
    fun offDayWeekdaysRoundTripAndParse() {
        val days = setOf(1, 3, 7)
        val encoded = SettingsCodec.encode(Settings(offDayWeekdays = days))
        assertEquals("1,3,7", encoded["offDayWeekdays"])
        assertEquals(days, SettingsCodec.decode(encoded).offDayWeekdays)
        assertEquals(emptySet<Int>(), SettingsCodec.decode(SettingsCodec.encode(Settings())).offDayWeekdays)
        assertEquals(setOf(3), SettingsCodec.decode(mapOf("offDayWeekdays" to "3,x")).offDayWeekdays)
    }

    @Test
    fun offDayWeekdaysFiltersOutOfRangeValues() {
        assertEquals(setOf(1, 7), SettingsCodec.decode(mapOf("offDayWeekdays" to "0,8,99,-3,1,7")).offDayWeekdays)
        assertEquals(emptySet<Int>(), SettingsCodec.decode(mapOf("offDayWeekdays" to "0,8")).offDayWeekdays)
    }

    @Test
    fun wakeStartedAtRejectsImplausibleEpochs() {
        assertNull(SettingsCodec.decode(mapOf("wakeStartedAt" to Long.MAX_VALUE.toString())).wakeStartedAt)
        assertNull(SettingsCodec.decode(mapOf("wakeStartedAt" to "-1")).wakeStartedAt)
        assertNull(SettingsCodec.decode(mapOf("wakeStartedAt" to "0")).wakeStartedAt)
        assertEquals(1_700_000_000_000L, SettingsCodec.decode(mapOf("wakeStartedAt" to "1700000000000")).wakeStartedAt)
        assertEquals(946_684_800_000L, SettingsCodec.decode(mapOf("wakeStartedAt" to "946684800000")).wakeStartedAt)
        assertEquals(4_102_444_800_000L, SettingsCodec.decode(mapOf("wakeStartedAt" to "4102444800000")).wakeStartedAt)
        assertNull(SettingsCodec.decode(mapOf("wakeStartedAt" to "4102444800001")).wakeStartedAt)
    }

    @Test
    fun onOffDayHonorsWeekdays() {
        val day = 20_000L
        val weekday = java.time.LocalDate.ofEpochDay(day).dayOfWeek.value
        val s = Settings(offDayWeekdays = setOf(weekday))
        assertTrue(s.onOffDay(day))
        assertFalse(s.onOffDay(day + 1))
    }

    @Test
    fun onOffDayCombinesSingleDayAndWeekdays() {
        val weekdayDay = 20_000L
        val weekday = java.time.LocalDate.ofEpochDay(weekdayDay).dayOfWeek.value
        val s = Settings(offDayEpochDay = 20_001L, offDayWeekdays = setOf(weekday))
        assertTrue(s.onOffDay(weekdayDay))
        assertTrue(s.onOffDay(20_001L))
        assertFalse(s.onOffDay(20_002L))
    }

    @Test
    fun borrowCapRoundTripsDefaultsAndClamps() {
        assertEquals("30", SettingsCodec.encode(Settings(borrowCapMin = 30))["borrowCapMin"])
        assertEquals(30, SettingsCodec.decode(mapOf("borrowCapMin" to "30")).borrowCapMin)
        // An advance is a loan: a fresh install has none until the user asks for one.
        assertEquals(0, SettingsCodec.decode(emptyMap()).borrowCapMin)
        // A legacy document written before borrowing existed has no key: credit stays off until opted in.
        assertEquals(0, SettingsCodec.decode(mapOf("resetPeriod" to "ROLLING")).borrowCapMin)
        assertEquals(15, SettingsCodec.decode(mapOf("borrowCapMin" to "15", "resetPeriod" to "ROLLING")).borrowCapMin)
        assertEquals(0, SettingsCodec.decode(mapOf("borrowCapMin" to "0")).borrowCapMin)
        assertEquals(120, SettingsCodec.decode(mapOf("borrowCapMin" to "500")).borrowCapMin)
        assertEquals(0, SettingsCodec.decode(mapOf("borrowCapMin" to "-4")).borrowCapMin)
    }

    @Test
    fun reserveKeepsAStoredValueInsideItsBand() {
        // A phone already at 15 or 30 keeps that number: the band is 0..30 and nothing is rewritten.
        assertEquals(15, SettingsCodec.decode(mapOf("reserveMax" to "15")).reserveMax)
        assertEquals(30, SettingsCodec.decode(mapOf("reserveMax" to "30")).reserveMax)
        assertEquals(30, SettingsCodec.decode(mapOf("reserveMax" to "99")).reserveMax)
        assertEquals(0, SettingsCodec.decode(mapOf("reserveMax" to "-5")).reserveMax)
        // The purse keeps minutes rather than granting them, so it defaults on at 20.
        assertEquals(20, SettingsCodec.decode(emptyMap()).reserveMax)
        assertEquals("20", SettingsCodec.encode(Settings())["reserveMax"])
    }

    @Test
    fun rollingExpiryClampsAStoredFourteenDayWindow() {
        // Minutes die at midnight now: the widest accepted lifetime is one day, so a stored 336 lands on 24.
        assertEquals(24, Settings.MAX_ROLLING_EXPIRY_HOURS)
        assertEquals(24, SettingsCodec.decode(mapOf("rollingExpiryHours" to "336")).rollingExpiryHours)
        assertEquals(1, SettingsCodec.decode(mapOf("rollingExpiryHours" to "0")).rollingExpiryHours)
        assertEquals(6, SettingsCodec.decode(mapOf("rollingExpiryHours" to "6")).rollingExpiryHours)
        assertEquals(24, SettingsCodec.decode(emptyMap()).rollingExpiryHours)
    }

    @Test
    fun passesDefaultOffAndRoundTrip() {
        // Buying a block is opt-in: the meter counts as the app is used, so an old document must not
        // resurrect the 5/10/15 gate.
        assertEquals(false, SettingsCodec.decode(emptyMap()).passes)
        assertFalse(SettingsCodec.decode(SettingsCodec.encode(Settings())).passes)
        assertTrue(SettingsCodec.decode(SettingsCodec.encode(Settings(passes = true))).passes)
    }

    @Test
    fun windDownDefaultsOffAndRoundTrips() {
        // An old backup has no key and must never opt in; the stored false/true round-trips.
        assertFalse(SettingsCodec.decode(emptyMap()).windDownEnabled)
        assertFalse(SettingsCodec.decode(SettingsCodec.encode(Settings())).windDownEnabled)
        assertTrue(SettingsCodec.decode(SettingsCodec.encode(Settings(windDownEnabled = true))).windDownEnabled)
    }

    @Test
    fun nagCapRoundTripsDefaultsAndClamps() {        val encoded = SettingsCodec.encode(Settings(nagCapPerDay = 5))
        assertEquals("5", encoded["nagCapPerDay"])
        assertEquals(5, SettingsCodec.decode(encoded).nagCapPerDay)
        assertNull(SettingsCodec.decode(mapOf("nagCapPerDay" to "")).nagCapPerDay)
        assertNull(SettingsCodec.decode(emptyMap()).nagCapPerDay)
        assertEquals(20, SettingsCodec.decode(mapOf("nagCapPerDay" to "99")).nagCapPerDay)
        assertEquals(0, SettingsCodec.decode(mapOf("nagCapPerDay" to "-3")).nagCapPerDay)
    }

    @Test
    fun wakeFieldsRoundTripAndAnOldDocumentWakesSilent() {
        // Ruling: the gate is off on a fresh install; anyone who turned it on keeps it (stored row).
        val fresh = SettingsCodec.decode(emptyMap())
        assertFalse(fresh.wakeGate)
        assertNull(fresh.wakeStartDay)
        assertTrue(SettingsCodec.decode(mapOf("wakeGate" to "true")).wakeGate)
        // A document written before the gate existed must not be surprised by it.
        val old = SettingsCodec.decode(mapOf("resetPeriod" to "ROLLING"))
        assertFalse(old.wakeGate)

        val started = Settings(wakeGate = false, wakeStartDay = 20_000L, wakeStartedAt = 1_700_000_000_000L)
        val back = SettingsCodec.decode(SettingsCodec.encode(started))
        assertFalse(back.wakeGate)
        assertEquals(20_000L, back.wakeStartDay)
        assertEquals(1_700_000_000_000L, back.wakeStartedAt)
    }

    @Test
    fun corruptMinuteFieldsClampAtDecode() {
        // A hand-edited backup holds minutes no picker can produce; decode is the last wall.
        val bedtime = SettingsCodec.decode(mapOf("bedtimeStartMin" to "9999"))
        assertEquals(1439, bedtime.bedtimeStartMin)
        val window = DailyWindow(bedtime.bedtimeStartMin, bedtime.bedtimeEndMin)
        assertTrue(window.contains(1439))
        assertFalse(window.contains(12 * 60))
        assertEquals(15, SettingsCodec.decode(mapOf("bedtimeGraceMin" to "99999")).bedtimeGraceMin)
        assertEquals(1, SettingsCodec.decode(mapOf("weakenCooldownMin" to "-30")).weakenCooldownMin)
        assertEquals(600, SettingsCodec.decode(mapOf("defaultTaskRewardMin" to "99999")).defaultTaskRewardMin)
        assertEquals(1439, SettingsCodec.decode(mapOf("dailyReportMin" to "5000")).dailyReportMin)
    }

    @Test
    fun boolAcceptsLooselyCasedFlags() {
        assertTrue(SettingsCodec.decode(mapOf("hardMode" to "TRUE")).hardMode)
        assertTrue(SettingsCodec.decode(mapOf("hardMode" to "1")).hardMode)
        // allDoneUnlock defaults to true, so a parsed "false"/"0" has to change it.
        assertFalse(SettingsCodec.decode(mapOf("allDoneUnlock" to "FALSE")).allDoneUnlock)
        assertFalse(SettingsCodec.decode(mapOf("allDoneUnlock" to "0")).allDoneUnlock)
        assertTrue(SettingsCodec.decode(mapOf("allDoneUnlock" to "yes")).allDoneUnlock)
    }

    @Test
    fun onVacationRejectsCorruptSpans() {
        // Restore is the only door to an absurd span; it must not switch blocking off for good.
        val corrupt = Settings(vacationFromDay = -5L, vacationToDay = 99_999L)
        assertFalse(corrupt.onVacation(0L))
        assertFalse(corrupt.onVacation(20_000L))
        val long = Settings(vacationFromDay = 20_000L, vacationToDay = 20_499L)
        assertFalse(long.onVacation(20_100L))
        val reversed = Settings(vacationFromDay = 20_010L, vacationToDay = 20_000L)
        assertFalse(reversed.onVacation(20_005L))
        // A span near the Long range must not wrap the subtraction into a small value.
        assertFalse(Settings(vacationFromDay = Long.MIN_VALUE + 1, vacationToDay = Long.MAX_VALUE).onVacation(0L))
        assertFalse(Settings(vacationFromDay = -9_000_000_000_000_000_000L, vacationToDay = 9_000_000_000_000_000_000L).onVacation(0L))
        assertFalse(Settings(vacationFromDay = Long.MAX_VALUE - 100, vacationToDay = Long.MAX_VALUE).onVacation(Long.MAX_VALUE - 50))
    }

    @Test
    fun decodeDropsADayThatCannotBeFormatted() {
        // LocalDate.ofEpochDay throws outside its range; a restored 1e15 must not reach the UI.
        val from = SettingsCodec.decode(mapOf("vacationFromDay" to "1000000000000000"))
        assertNull(from.vacationFromDay)
        val to = SettingsCodec.decode(mapOf("vacationToDay" to "1000000000000000"))
        assertNull(to.vacationToDay)
        assertEquals(20_000L, SettingsCodec.decode(mapOf("vacationFromDay" to "20000")).vacationFromDay)
        assertNull(SettingsCodec.decode(mapOf("offDayEpochDay" to "1000000000000000")).offDayEpochDay)
        assertNull(SettingsCodec.decode(mapOf("wakeStartDay" to "1000000000000000")).wakeStartDay)
        assertEquals(20_000L, SettingsCodec.decode(mapOf("offDayEpochDay" to "20000")).offDayEpochDay)
        assertEquals(20_000L, SettingsCodec.decode(mapOf("wakeStartDay" to "20000")).wakeStartDay)
    }

    @Test
    fun onVacationHonorsANormalRange() {
        val s = Settings(vacationFromDay = 20_000L, vacationToDay = 20_006L)
        assertTrue(s.onVacation(20_000L))
        assertTrue(s.onVacation(20_003L))
        assertTrue(s.onVacation(20_006L))
        assertFalse(s.onVacation(19_999L))
        assertFalse(s.onVacation(20_007L))
        assertFalse(Settings().onVacation(20_000L))
    }

    @Test
    fun weekStartsOnRejectsADayTheChipsCannotShow() {
        // The chips offer MON/SAT/SUN only; a restored TUESDAY would leave every chip unselected.
        assertEquals(java.time.DayOfWeek.MONDAY, SettingsCodec.decode(mapOf("weekStartsOn" to "TUESDAY")).weekStartsOn)
        assertEquals(java.time.DayOfWeek.MONDAY, SettingsCodec.decode(mapOf("weekStartsOn" to "nonsense")).weekStartsOn)
        assertEquals(java.time.DayOfWeek.MONDAY, SettingsCodec.decode(emptyMap()).weekStartsOn)
        assertEquals(java.time.DayOfWeek.SATURDAY, SettingsCodec.decode(mapOf("weekStartsOn" to "SATURDAY")).weekStartsOn)
        assertEquals(java.time.DayOfWeek.SUNDAY, SettingsCodec.decode(mapOf("weekStartsOn" to "SUNDAY")).weekStartsOn)
    }

    @Test
    fun defaultSettingsRoundTripsToTheSameDocument() {
        val once = SettingsCodec.encode(Settings())
        assertEquals(once, SettingsCodec.encode(SettingsCodec.decode(once)))
    }
}
