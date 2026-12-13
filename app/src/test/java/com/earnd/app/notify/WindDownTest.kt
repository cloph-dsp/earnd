package com.earnd.app.notify

import com.earnd.app.data.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class WindDownTest {
    private val fri = LocalDate.of(2026, 3, 27) // a weekday: no quiet-end shift (see DayStartTest)

    @Test fun minuteOfDayIsLeadBeforeBedtimeAndWraps() {
        assertEquals(22 * 60 + 30, WindDown.minuteOfDay(Settings(bedtimeStartMin = 23 * 60)))
        assertEquals(23 * 60 + 40, WindDown.minuteOfDay(Settings(bedtimeStartMin = 10)))
    }

    @Test fun shouldPostRespectsEnabledAndQuietWindow() {
        val on = Settings(windDownEnabled = true)
        val at = WindDown.minuteOfDay(on) // 22:30, outside the default quiet window (00:00-08:00)
        assertEquals(22 * 60 + 30, at)
        assertTrue(WindDown.shouldPost(on, fri, at))
        assertFalse(WindDown.shouldPost(Settings(), fri, at))
        assertFalse(WindDown.shouldPost(on.copy(quietStartMin = 22 * 60), fri, at))
    }

    @Test fun shouldPostSwallowsNearTheDailyReport() {
        val at = 22 * 60 + 30
        val on = Settings(windDownEnabled = true, dailyReportEnabled = true, dailyReportMin = 21 * 60)
        assertTrue(WindDown.shouldPost(on, fri, at))
        assertFalse(WindDown.shouldPost(on.copy(dailyReportMin = 22 * 60 + 20), fri, at))
    }

    @Test fun nearIsCircular() {
        assertTrue(WindDown.near(23 * 60 + 40, 30, 60))
        assertFalse(WindDown.near(21 * 60, 22 * 60 + 30, 60))
    }
}
