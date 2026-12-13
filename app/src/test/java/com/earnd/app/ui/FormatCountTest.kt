package com.earnd.app.ui

import com.earnd.app.i18n.TestStr
import com.earnd.app.ui.common.formatCount
import java.util.Locale
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class FormatCountTest {
    private lateinit var previous: Locale

    @Before fun setUp() {
        previous = Locale.getDefault()
        Locale.setDefault(Locale.US)
    }

    @After fun tearDown() {
        Locale.setDefault(previous)
    }

    @Test fun belowThousandUngrouped() = assertEquals("999", formatCount(999))

    @Test fun thousandsGrouped() {
        assertEquals("1,000", formatCount(1000))
        assertEquals("1,234,567", formatCount(1234567))
    }

    @Test fun testStrUninstallRestoresPriorLocale() {
        Locale.setDefault(Locale.FRENCH)
        TestStr.install()
        assertEquals(Locale.ENGLISH, Locale.getDefault())
        TestStr.uninstall()
        assertEquals(Locale.FRENCH, Locale.getDefault())
    }
}
