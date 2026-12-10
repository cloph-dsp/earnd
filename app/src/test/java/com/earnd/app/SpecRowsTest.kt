package com.earnd.app

import com.earnd.app.data.Settings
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

    @Test fun nineRows() {
        assertEquals(9, specRows(Settings()).size)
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
