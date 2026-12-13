package com.earnd.app

import com.earnd.app.data.Settings
import com.earnd.app.data.entity.ResetPeriod
import com.earnd.app.i18n.Str
import com.earnd.app.i18n.TestStr
import com.earnd.app.ui.settings.specRows
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SpecRowsTest {
    @Before fun strings() = TestStr.install()

    private fun rendered(s: Settings, res: Int): String {
        val (id, args) = specRows(s).first { it.first == res }
        return Str.get(id, *args)
    }

    @Test fun creditRowFollowsTheProductDefault() {
        // Borrowing is on by default, so a fresh install carries the credit row as its ninth line.
        val defaults = specRows(Settings()).map { it.first }
        assertEquals(9, defaults.size)
        assertTrue(defaults.contains(R.string.settings_spec_credit))
        // Turned off, the row disappears rather than describing "up to 0 min".
        val off = specRows(Settings(borrowCapMin = 0)).map { it.first }
        assertEquals(8, off.size)
        assertTrue(!off.contains(R.string.settings_spec_credit))
        assertTrue(off.contains(R.string.settings_spec_reserve))
    }

    @Test fun reserveRowDisappearsWhenReserveIsOff() {
        val off = specRows(Settings(reserveMax = 0, borrowCapMin = 0)).map { it.first }
        assertTrue(!off.contains(R.string.settings_spec_reserve))
        assertEquals(7, off.size)
    }

    @Test fun creditAndReserveGatesAreIndependent() {
        val rows = specRows(Settings(borrowCapMin = 0, reserveMax = 15)).map { it.first }
        assertTrue(!rows.contains(R.string.settings_spec_credit))
        assertTrue(rows.contains(R.string.settings_spec_reserve))
    }

    @Test fun creditRowAppearsOnlyWhenCreditIsOn() {
        val off = specRows(Settings(borrowCapMin = 0)).map { it.first }
        val on = specRows(Settings(borrowCapMin = 60)).map { it.first }
        assertTrue(!off.contains(R.string.settings_spec_credit))
        assertTrue(on.contains(R.string.settings_spec_credit))
    }

    @Test fun expiryRowFollowsLiveSetting() {
        assertTrue(rendered(Settings(), R.string.settings_spec_expiry).contains("24 h"))
        val changed = rendered(Settings(rollingExpiryHours = 48), R.string.settings_spec_expiry)
        assertTrue(changed.contains("48 h"))
        assertTrue(!changed.contains("24 h"))
    }

    @Test fun reserveAndCreditRowsFollowLiveSettings() {
        val s = Settings(reserveMax = 30, borrowCapMin = 60)
        assertTrue(rendered(s, R.string.settings_spec_reserve).contains("30 min"))
        assertTrue(rendered(s, R.string.settings_spec_credit).contains("60 min"))
    }

    @Test fun rollingOnlyRowsAppearOnlyInRollingMode() {
        val rolling = specRows(Settings(resetPeriod = ResetPeriod.ROLLING, borrowCapMin = 60)).map { it.first }
        val daily = specRows(Settings(resetPeriod = ResetPeriod.DAILY, borrowCapMin = 60)).map { it.first }
        listOf(R.string.settings_spec_expiry, R.string.settings_spec_reserve, R.string.settings_spec_credit).forEach {
            assertTrue(rolling.contains(it))
            assertTrue(!daily.contains(it))
        }
        listOf(
            R.string.settings_spec_focus, R.string.settings_spec_stopwatch, R.string.settings_spec_overflow,
            R.string.settings_spec_comeback_on, R.string.settings_spec_alldone_on, R.string.settings_spec_debt,
        ).forEach { assertTrue(daily.contains(it)) }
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
    }
}
