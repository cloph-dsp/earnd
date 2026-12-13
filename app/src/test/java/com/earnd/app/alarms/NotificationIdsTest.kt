package com.earnd.app.alarms

import com.earnd.app.data.entity.OwnerKind
import com.earnd.app.focus.FocusNotifier
import com.earnd.app.notify.NotifyChannels
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationIdsTest {
    @Test fun upcomingBandIsClearOfEveryScalarId() {
        val lo = UpcomingNotifier.notifId(OwnerKind.TASK, 0)
        val hi = UpcomingNotifier.notifId(OwnerKind.HABIT, 9_999)
        val scalar = listOf(AlarmKeys.NOTIF_PENDING, AlarmKeys.NOTIF_RING, AlarmKeys.NOTIF_GUARD_OFF,
            AlarmKeys.NOTIF_MISSED, FocusNotifier.ID_ONGOING, FocusNotifier.ID_DONE,
            NotifyChannels.ID_MORNING, NotifyChannels.ID_REPORT)
        assertEquals(scalar.size, scalar.toSet().size)          // the 8 are pairwise distinct
        assertTrue(scalar.none { it in lo..hi })
    }

    @Test fun upcomingIdsAreUniquePerItem() {                    // kills the old *100_003 modulo
        val ids = OwnerKind.values().flatMap { k -> (0L..9_999L).map { UpcomingNotifier.notifId(k, it) } }
        assertEquals(20_000, ids.toSet().size)
        assertNotEquals(UpcomingNotifier.notifId(OwnerKind.TASK, 5), UpcomingNotifier.notifId(OwnerKind.HABIT, 2))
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
        assertEquals(100_000, AlarmKeys.NOTIF_UPCOMING_BASE)
        assertEquals(10_000, AlarmKeys.NOTIF_KIND_STRIDE)
    }
}
