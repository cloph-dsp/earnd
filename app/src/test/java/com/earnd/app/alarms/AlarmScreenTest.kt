package com.earnd.app.alarms

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AlarmScreenTest {
    private val self = "com.cloph.earnd"

    @Test fun aDarkScreenGetsTheAlarm() {
        assertTrue(AlarmTakeover.takesOver(interactive = false, locked = true, foreground = "com.example.recorder", self = self))
        assertTrue(AlarmTakeover.takesOver(interactive = false, locked = false, foreground = null, self = self))
    }

    @Test fun aLockedPhoneGetsTheAlarm() {
        assertTrue(AlarmTakeover.takesOver(interactive = true, locked = true, foreground = "com.example.recorder", self = self))
    }

    @Test fun anAppInFrontKeepsItsScreen() {
        // The recording case: the alarm must not pause the app the user is working in.
        assertFalse(AlarmTakeover.takesOver(interactive = true, locked = false, foreground = "com.example.recorder", self = self))
        assertFalse(AlarmTakeover.takesOver(interactive = true, locked = false, foreground = "com.google.android.apps.maps", self = self))
    }

    @Test fun withNoForegroundSeenTheAlarmStillOpens() {
        // Accessibility service off: we cannot know, so keep the old louder behaviour.
        assertTrue(AlarmTakeover.takesOver(interactive = true, locked = false, foreground = null, self = self))
    }
}
