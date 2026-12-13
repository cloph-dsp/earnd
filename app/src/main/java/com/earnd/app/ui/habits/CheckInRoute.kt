package com.earnd.app.ui.habits

import android.util.Log
import android.widget.Toast
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.earnd.app.ServiceLocator
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.earnd.app.R
import com.earnd.app.data.entity.HabitEntity
import com.earnd.app.domain.FocusOption
import com.earnd.app.domain.HabitProgress
import com.earnd.app.domain.HabitService
import com.earnd.app.domain.TimedHabit
import com.earnd.app.domain.today
import com.earnd.app.ui.common.launchUi
import com.earnd.app.ui.common.runGuarded
import com.earnd.app.widgets.TapNonce
import com.earnd.app.widgets.WidgetRefresher

/**
 * Target of earnd://checkin?habitId=: tap habits are checked in at once, photo habits open the camera,
 * timed habits ask how long it was. A tick records what was done; only Start runs the timer.
 */
@Composable
fun CheckInRoute(habitId: Long, ts: Long = -1L, onNeedsPhoto: () -> Unit, onDone: () -> Unit) {
    var askAmount by remember { mutableStateOf<HabitEntity?>(null) }
    var askDuration by remember { mutableStateOf<Pair<HabitEntity, List<FocusOption>>?>(null) }
    val ctx = LocalContext.current
    LaunchedEffect(habitId, ts) {
        runGuarded({
            val h = ServiceLocator.db.habitDao().get(habitId)
            if (h == null || h.archived) onDone() else {
                val s = ServiceLocator.settings.current()
                when (ServiceLocator.habitService.checkInKind(h, s)) {
                    HabitService.CheckInKind.FOCUS -> askDuration = h to TimedHabit.options(h, s)
                    HabitService.CheckInKind.PHOTO -> onNeedsPhoto()
                    HabitService.CheckInKind.AMOUNT -> askAmount = h
                    HabitService.CheckInKind.TAP -> {
                        val summary = runCatching { ServiceLocator.habitService.daySummary(ServiceLocator.clock.today()) }
                            .onFailure { Log.e("Earnd", "Check-in summary load failed", it) }.getOrNull()
                        val entry = summary?.firstOrNull { it.habit.id == habitId }
                        // Unknown tap gate never pays: this route is a pure earn entry (deep link/widget). Contrast AlarmActions.done, where not paying strands a ringing nag.
                        // Gate before claim (as the widget does) so a failed gate or a throwing summary never burns the nonce; a replayed link (same ts) still pays nothing, legacy links (ts<=0) never claim.
                        try {
                            tapCheckIn(
                                gateOpen = summary != null && HabitProgress.tapAllowed(entry, true),
                                claim = { TapNonce.claim(ServiceLocator.settings, habitId, ts, ServiceLocator.clock.now()) },
                                pay = { ServiceLocator.habitService.checkIn(habitId) },
                            )
                        } finally {
                            // Refresh even when pay threw (the nonce is already burned), so the
                            // widget does not keep showing the pre-tap state.
                            runCatching { WidgetRefresher.updateAll(ctx) }
                        }
                        onDone()
                    }
                }
            }
        }, onError = {
            Toast.makeText(ctx, R.string.home_check_in_failed, Toast.LENGTH_SHORT).show(); onDone()
        })
    }
    askAmount?.let { h ->
        AmountDialog(h, onDismiss = onDone) { amount ->
            askAmount = null
            launchUi({ ServiceLocator.habitService.checkIn(h.id, quantity = amount); onDone() }) {
                Toast.makeText(ctx, R.string.home_check_in_failed, Toast.LENGTH_SHORT).show(); onDone()
            }
        }
    }
    askDuration?.let { (h, opts) ->
        DurationDialog(h, opts, onDismiss = onDone) { _, reward ->
            askDuration = null
            launchUi({
                ServiceLocator.habitService.checkInWithBonus(h.id, rewardOverride = reward)
                onDone()
            }) {
                Toast.makeText(ctx, R.string.home_check_in_failed, Toast.LENGTH_SHORT).show(); onDone()
            }
        }
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
}

/**
 * A tap pays only after its gate opens and the nonce is free: gate, then claim, then pay, as the
 * widget orders it. A closed gate or a replayed link never claims and never pays.
 */
internal suspend fun tapCheckIn(
    gateOpen: Boolean,
    claim: suspend () -> Boolean,
    pay: suspend () -> Unit,
): Boolean {
    if (!gateOpen || !claim()) return false
    pay()
    return true
}
