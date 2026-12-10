package com.earnd.app.blocking

import android.content.Context
import android.content.Intent
import com.earnd.app.ServiceLocator
import com.earnd.app.alarms.AlarmRingService
import com.earnd.app.domain.WakeDay
import com.earnd.app.domain.today

/**
 * Shows the morning gate on the first unlock of a new day, until the user says the day has begun.
 * Dismissing it only hides it: it returns on the next unlock.
 */
object WakeGate {
    private const val EXTRA = "com.earnd.app.blocking.WAKE"

    @Volatile private var visible = false

    fun showing(): Boolean = visible

    fun setShowing(value: Boolean) { visible = value }

    /** Shows the gate when it is due; called from the guard service on unlock. */
    suspend fun maybeShow(context: Context) {
        if (visible) return
        // A ringing alarm owns the screen; the gate must not stack on top of it.
        if (AlarmRingService.ringingOwner() != null) return
        // Nor over a phone call: "has the day begun?" is not the question to ask mid-call.
        if (onCall(context)) return
        val s = ServiceLocator.settings.current()
        if (!s.wakeGate) return
        val clock = ServiceLocator.clock
        if (s.onVacation(clock.today().toEpochDay()) || s.onOffDay(clock.today().toEpochDay())) return
        if (WakeDay.started(s, clock)) return
        // `visible` follows onResume/onPause: a gate that never reached the screen must not block the next unlock.
        runCatching { context.startActivity(intent(context)) }
    }

    private fun onCall(context: Context): Boolean = runCatching {
        val tm = context.getSystemService(android.telephony.TelephonyManager::class.java)
        tm != null && tm.callState != android.telephony.TelephonyManager.CALL_STATE_IDLE
    }.getOrDefault(false)

    fun intent(context: Context): Intent =
        Intent(context, WakeGateActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
            .putExtra(EXTRA, true)
}
