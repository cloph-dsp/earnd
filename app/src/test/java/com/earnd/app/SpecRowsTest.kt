package com.earnd.app

import com.earnd.app.data.Settings
import com.earnd.app.data.entity.ResetPeriod
import com.earnd.app.i18n.Str
import com.earnd.app.i18n.TestStr
import com.earnd.app.ui.settings.specRows
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SpecRowsTest {
    @Before fun strings() = TestStr.install()
    @After fun uninstallStrings() = TestStr.uninstall()

    private fun rendered(s: Settings, res: Int): String {
        val (id, args) = specRows(s).first { it.first == res }
        return Str.get(id, *args)
    }

    @Test fun defaultsCarryNineRowsWithoutACreditLine() {
        // Credit is off until asked for, so a fresh install has no advance to describe.
        val defaults = specRows(Settings()).map { it.first }
        assertEquals(9, defaults.size)
        assertTrue(!defaults.contains(R.string.settings_spec_credit))
        assertTrue(defaults.contains(R.string.settings_spec_reserve))
        assertTrue(defaults.contains(R.string.settings_spec_lump))
        // Asking for credit adds the row back.
        assertTrue(specRows(Settings(borrowCapMin = 60)).map { it.first }.contains(R.string.settings_spec_credit))
    }

    @Test fun reserveRowDisappearsWhenReserveIsOff() {
        val off = specRows(Settings(reserveMax = 0, borrowCapMin = 0)).map { it.first }
        assertTrue(!off.contains(R.string.settings_spec_reserve))
        assertEquals(8, off.size)
    }

    @Test fun creditAndReserveGatesAreIndependent() {
        val rows = specRows(Settings(borrowCapMin = 0, reserveMax = 15)).map { it.first }
        assertTrue(!rows.contains(R.string.settings_spec_credit))
        assertTrue(rows.contains(R.string.settings_spec_reserve))
    }

    @Test fun expiryRowFollowsLiveSetting() {
        assertTrue(rendered(Settings(), R.string.settings_spec_expiry).contains("24 h"))
        val changed = rendered(Settings(rollingExpiryHours = 12), R.string.settings_spec_expiry)
        assertTrue(changed.contains("12 h"))
        assertTrue(!changed.contains("24 h"))
    }

    @Test fun reserveAndCreditRowsFollowLiveSettings() {
        val s = Settings(reserveMax = 30, borrowCapMin = 60)
        assertTrue(rendered(s, R.string.settings_spec_reserve).contains("30 min"))
        assertTrue(rendered(s, R.string.settings_spec_credit).contains("60 min"))
    }

    @Test fun expiryAndReserveDescribeTheBankInEveryMode() {
        // Minutes die at midnight whatever the reset mode, so these are not rolling-only rows.
        val daily = specRows(Settings(resetPeriod = ResetPeriod.DAILY, reserveMax = 20)).map { it.first }
        val weekly = specRows(Settings(resetPeriod = ResetPeriod.WEEKLY, reserveMax = 20)).map { it.first }
        val rolling = specRows(Settings(resetPeriod = ResetPeriod.ROLLING, reserveMax = 20, borrowCapMin = 60)).map { it.first }
        listOf(daily, weekly, rolling).forEach { rows ->
            assertTrue(rows.contains(R.string.settings_spec_expiry))
            assertTrue(rows.contains(R.string.settings_spec_reserve))
        }
        // Credit is still the rolling-only advance: no other mode lends unearned minutes.
        assertTrue(rolling.contains(R.string.settings_spec_credit))
        assertTrue(!daily.contains(R.string.settings_spec_credit))
        assertTrue(!weekly.contains(R.string.settings_spec_credit))
        listOf(
            R.string.settings_spec_focus, R.string.settings_spec_stopwatch, R.string.settings_spec_overflow,
            R.string.settings_spec_lump, R.string.settings_spec_comeback_on, R.string.settings_spec_alldone_on,
            R.string.settings_spec_debt,
        ).forEach { assertTrue(daily.contains(it)) }
    }

    @Test fun lumpRowIsUnconditionalAndStatesTheFlatTenMinutes() {
        // Every mode pays the lump now, and it does not follow any setting: the row never hides.
        listOf(ResetPeriod.DAILY, ResetPeriod.WEEKLY, ResetPeriod.ROLLING).forEach { p ->
            val text = rendered(Settings(resetPeriod = p, reserveMax = 0), R.string.settings_spec_lump)
            assertTrue(text, text.contains("+10 min"))
            assertTrue(text, text.contains("6 h"))
            assertTrue(text, text.contains("midnight"))
        }
    }

    @Test fun comebackAndAllDoneRowsSwitchOnLiveSettings() {
        val on = Settings(comebackBonus = true, allDoneUnlock = true)
        val off = Settings(comebackBonus = false, allDoneUnlock = false)
        assertNotEquals(
            specRows(on).first { it.first == R.string.settings_spec_comeback_on }.first,
            specRows(off).first { it.first == R.string.settings_spec_comeback_off }.first,
        )
        assertTrue(rendered(on, R.string.settings_spec_comeback_on).contains("on:"))
        assertTrue(rendered(off, R.string.settings_spec_comeback_off).contains("off:"))
        assertTrue(rendered(on, R.string.settings_spec_alldone_on).contains("on:"))
        assertTrue(rendered(off, R.string.settings_spec_alldone_off).contains("off:"))
        // The all-done row states the window it opens, not the lump: the two are separate figures.
        assertTrue(!rendered(on, R.string.settings_spec_alldone_on).contains("+10"))
    }
}
