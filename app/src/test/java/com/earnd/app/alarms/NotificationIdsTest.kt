package com.earnd.app.alarms

import com.earnd.app.data.entity.OwnerKind
import com.earnd.app.focus.FocusNotifier
import com.earnd.app.notify.NotifyChannels
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationIdsTest {
    @Test fun upcomingTagsAreUniquePerItem() {                   // kills both the *100_003 modulo and the 10k stride
        val ids = OwnerKind.values().flatMap { k ->
            ((0L..9_999L) + 10_000L + 1_000_000_000L).map { UpcomingNotifier.upcomingTag(k, it) }
        }
        assertEquals(OwnerKind.values().size * 10_002, ids.toSet().size)
        assertNotEquals(UpcomingNotifier.upcomingTag(OwnerKind.TASK, 5), UpcomingNotifier.upcomingTag(OwnerKind.HABIT, 2))
        // The old band collided at exactly these: notifId(TASK, 10_000) == notifId(HABIT, 0).
        assertNotEquals(UpcomingNotifier.upcomingTag(OwnerKind.TASK, 10_000), UpcomingNotifier.upcomingTag(OwnerKind.HABIT, 0))
    }

    @Test fun scalarIdsKeepTheirCensus() {                       // a renumber has to be deliberate
        assertEquals(4100, AlarmKeys.NOTIF_PENDING)
        assertEquals(4101, AlarmKeys.NOTIF_RING)
        assertEquals(4102, AlarmKeys.NOTIF_GUARD_OFF)
        assertEquals(4103, AlarmKeys.NOTIF_MISSED)
        assertEquals(4201, FocusNotifier.ID_ONGOING)
        assertEquals(4202, FocusNotifier.ID_DONE)
        assertEquals(4301, NotifyChannels.ID_MORNING)
        assertEquals(4302, NotifyChannels.ID_REPORT)
        assertEquals(4303, NotifyChannels.ID_WIND_DOWN)
        val scalar = listOf(AlarmKeys.NOTIF_PENDING, AlarmKeys.NOTIF_RING, AlarmKeys.NOTIF_GUARD_OFF,
            AlarmKeys.NOTIF_MISSED, FocusNotifier.ID_ONGOING, FocusNotifier.ID_DONE,
            NotifyChannels.ID_MORNING, NotifyChannels.ID_REPORT, NotifyChannels.ID_WIND_DOWN)
        assertEquals(scalar.size, scalar.toSet().size)           // the 9 are pairwise distinct
        assertTrue(scalar.none { it == 0 })                      // 0 is the id slot of every tag notify/cancel
    }
}
