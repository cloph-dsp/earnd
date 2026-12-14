package com.earnd.app.focus

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import com.earnd.app.R
import com.earnd.app.ServiceLocator
import com.earnd.app.data.Settings
import com.earnd.app.data.entity.FocusSessionEntity
import com.earnd.app.data.entity.FocusState
import com.earnd.app.data.entity.RewardMode
import com.earnd.app.domain.HabitDay
import com.earnd.app.domain.clampReward
import com.earnd.app.domain.today
import com.earnd.app.ui.habits.HabitRules
import com.earnd.app.ui.common.launchUi
import com.earnd.app.ui.theme.Earnd
import com.earnd.app.ui.theme.EarndTheme
import com.earnd.app.ui.theme.Num
import com.earnd.app.ui.theme.NumberStyle
import kotlinx.coroutines.delay

/**
 * Full-screen focus timer. Shown over the lock screen; Back asks to stop, and the guard brings it
 * back whenever another app comes to the front. Cancel asks first and discards the progress.
 */
class FocusActivity : ComponentActivity() {
    private var askCancel by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ServiceLocator.init(applicationContext)
        enableEdgeToEdge()
        setShowWhenLocked(true)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { askCancel = true }
        })
        askCancel = savedInstanceState?.getBoolean(KEY_ASK_CANCEL, false)
            ?: intent.getBooleanExtra(EXTRA_ASK_CANCEL, false)
        setContent {
            EarndTheme {
                val session by remember { ServiceLocator.focus.observe() }.collectAsState(initial = LOADING)
                val outcome by remember { ServiceLocator.focus.outcome }.collectAsState(initial = null)
                var keepOn by rememberSaveable { mutableStateOf(false) }
                LaunchedEffect(keepOn) {
                    if (keepOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
                val s = session
                LaunchedEffect(s) {
                    if (s !== LOADING && (s == null || s.state == FocusState.CANCELLED)) finish()
                    if (s?.state == FocusState.DONE) { delay(2_500); finish() }
                }
                if (s != null && s !== LOADING) {
                    FocusScreen(
                        s, keepOn, onKeepOn = { keepOn = it },
                        askCancel = askCancel, onAskCancel = { askCancel = it },
                        onCancel = { launchUi({ ServiceLocator.focus.cancel() }) { Toast.makeText(this@FocusActivity, R.string.common_something_failed, Toast.LENGTH_LONG).show() } },
                        outcome = outcome,
                        onFinish = { launchUi({ ServiceLocator.focus.finishStopwatch() }) { Toast.makeText(this@FocusActivity, R.string.common_something_failed, Toast.LENGTH_LONG).show() } },
                    )
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_ASK_CANCEL, askCancel)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(EXTRA_ASK_CANCEL, false)) askCancel = true
    }

    companion object {
        private const val EXTRA_ASK_CANCEL = "com.earnd.app.focus.ASK_CANCEL"
        private const val KEY_ASK_CANCEL = "com.earnd.app.focus.ASK_CANCEL_STATE"
        private val LOADING = FocusSessionEntity(id = -1, habitId = -1, startedAt = 0, durationMs = 0)

        fun intent(context: Context, askCancel: Boolean = false): Intent =
            Intent(context, FocusActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(EXTRA_ASK_CANCEL, askCancel)
    }
}

@Composable
private fun FocusScreen(
    s: FocusSessionEntity,
    keepOn: Boolean,
    onKeepOn: (Boolean) -> Unit,
    askCancel: Boolean,
    onAskCancel: (Boolean) -> Unit,
    onCancel: () -> Unit,
    outcome: FocusOutcome? = null,
    onFinish: () -> Unit = {},
) {
    val p = Earnd.palette
    val clock = ServiceLocator.clock
    var now by remember { mutableLongStateOf(clock.now()) }
    var monoNow by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    // Display anchor captured at first sight of this session, saveable across rotation.
    // shortcut: a process-death restore re-derives it from wall (wall-only fallback, like the
    // manager's missing pair); refine only if a jump is seen landing before first composition.
    var pairFor by rememberSaveable { mutableLongStateOf(0L) }
    var pairStartElapsed by rememberSaveable { mutableLongStateOf(0L) }
    LaunchedEffect(s.startedAt) {
        if (pairFor != s.startedAt) {
            pairFor = s.startedAt
            pairStartElapsed = (SystemClock.elapsedRealtime() - (clock.now() - s.startedAt).coerceAtLeast(0L)).coerceAtLeast(0L)
        }
    }
    // Virtual wall "now" paired with monotonic time: every dial read below consumes this.
    val shownNow = s.startedAt + FocusMath.displayElapsed(s.startedAt, pairStartElapsed, now, monoNow)
    LaunchedEffect(s) {
        while (s.state == FocusState.ACTIVE) {
            now = clock.now(); monoNow = SystemClock.elapsedRealtime()
            val virtualNow = s.startedAt + FocusMath.displayElapsed(s.startedAt, pairStartElapsed, now, monoNow)
            if (FocusMath.isDue(s, virtualNow)) { ServiceLocator.focus.completeIfDue(); break }
            delay(250)
        }
    }
    var name by remember { mutableStateOf("") }
    LaunchedEffect(s.taskId, s.habitId) {
        name = if (s.taskId != null) ServiceLocator.db.taskDao().get(s.taskId)?.title.orEmpty()
        else ServiceLocator.db.habitDao().get(s.habitId)?.name.orEmpty()
    }
    val done = s.state == FocusState.DONE
    val total = s.durationMs / 60_000L
    val progress = if (done) 1f else FocusMath.progress(s, shownNow)
    var habit by remember { mutableStateOf<com.earnd.app.data.entity.HabitEntity?>(null) }
    LaunchedEffect(s.taskId, s.habitId) {
        habit = if (s.taskId != null) null else ServiceLocator.db.habitDao().get(s.habitId)
    }
    // Expected pay, loaded live so check-ins during the session move the promise.
    var settings by remember { mutableStateOf<Settings?>(null) }
    var allDays by remember { mutableStateOf<List<HabitDay>>(emptyList()) }
    var taskReward by remember { mutableStateOf<Int?>(null) }
    var taskNet by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(s.taskId, s.habitId, s.startedAt, now / 60_000L) {
        if (s.taskId != null) {
            taskReward = ServiceLocator.db.taskDao().get(s.taskId)?.rewardMinutes
            taskNet = ServiceLocator.timeBank.netAllForTask(s.taskId)
        } else {
            settings = ServiceLocator.settings.current()
            allDays = ServiceLocator.habitService.daySummary(clock.today())
        }
    }
    val day = allDays.firstOrNull { it.habit.id == s.habitId }
    // Receipt mirrored saveable so it survives rotation/process death during the DONE dwell.
    var resStarted by rememberSaveable { mutableLongStateOf(0L) }
    var resKind by rememberSaveable { mutableStateOf("") }
    var resEarned by rememberSaveable { mutableIntStateOf(0) }
    var resBonus by rememberSaveable { mutableIntStateOf(0) }
    var resDayBonus by rememberSaveable { mutableIntStateOf(0) }
    val matched = outcome?.takeIf { it.startedAt == s.startedAt }
    LaunchedEffect(matched?.startedAt, matched?.kind) {
        matched?.let {
            resStarted = it.startedAt; resKind = it.kind.name
            resEarned = it.earned; resBonus = it.bonus; resDayBonus = it.dayBonus
        }
    }
    val displayOutcome = matched ?: if (resStarted == s.startedAt && resKind.isNotEmpty())
        FocusOutcome(resStarted, FocusOutcomeKind.valueOf(resKind), resEarned, resBonus, resDayBonus) else null
    fun expectedFor(override: Int?): Int? {
        val st = settings ?: return null
        val d = day ?: return null
        return HabitRules.focusRewardOfDay(d, st, allDays, override)
    }
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val reward = s.rewardMinutes ?: habit?.minutesPerCheckIn
    var askFinish by rememberSaveable { mutableStateOf(false) }
    val minSession = habit?.let { com.earnd.app.domain.TimedHabit.minSession(it) } ?: 0
    LaunchedEffect(s.stopwatch) { while (s.stopwatch && s.state == FocusState.ACTIVE) { now = clock.now(); monoNow = SystemClock.elapsedRealtime(); delay(500) } }

    Column(
        Modifier.fillMaxSize().background(p.bg).safeDrawingPadding().verticalScroll(rememberSaveable(saver = ScrollState.Saver) { ScrollState(0) })
            .padding(horizontal = 24.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(if (done) stringResource(R.string.focus_done) else if (s.stopwatch) stringResource(R.string.focus_practising) else stringResource(R.string.focus_focusing), style = MaterialTheme.typography.labelLarge, color = p.secondary)
        // The habit is the screen's heading: TalkBack can jump straight to what the timer is for.
        Text(
            name, style = MaterialTheme.typography.titleLarge, color = p.text, textAlign = TextAlign.Center,
            maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp).semantics { heading() },
        )
        Spacer(Modifier.height(16.dp))
        // Dial 200dp at 312dp wide: the subline is at most ~285dp wide at the 52sp reading, and the
        // column then leaves Finish/Cancel above a ~640dp content height instead of under a scroll.
        Box(Modifier.size(200.dp), contentAlignment = Alignment.Center) {
            val track = p.line
            val amber = p.amber
            Canvas(Modifier.fillMaxSize()) {
                val stroke = 6.dp.toPx()
                val topLeft = Offset(stroke / 2, stroke / 2)
                val arc = Size(size.width - stroke, size.height - stroke)
                drawArc(track, 0f, 360f, false, topLeft, arc, style = Stroke(stroke))
                val sweep = if (s.stopwatch || done) progress else (1f - progress).coerceIn(0f, 1f)
                drawArc(amber, -90f, 360f * sweep, false, topLeft, arc, style = Stroke(stroke, cap = StrokeCap.Butt))
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                val dialText = when {
                    done -> stringResource(R.string.focus_minutes, total)
                    s.stopwatch -> FocusMath.clockFloor(FocusMath.elapsedMs(s, shownNow))
                    else -> FocusMath.clockCeil(FocusMath.remainingMs(s, shownNow))
                }
                Text(
                    dialText,
                    style = NumberStyle.copy(fontSize = FocusMath.dialSpFor(dialText).sp, lineHeight = 56.sp), color = if (done) p.amber else p.text,
                    maxLines = 1, softWrap = false, textAlign = TextAlign.Center,
                )
                val subline = when {
                    done -> displayOutcome?.let { o ->
                        val bonusTot = o.bonus + o.dayBonus
                        when {
                            o.kind == FocusOutcomeKind.FAILED -> stringResource(R.string.focus_result_failed)
                            o.kind == FocusOutcomeKind.TOO_SHORT -> stringResource(R.string.focus_result_too_short)
                            o.earned == 0 && bonusTot == 0 -> stringResource(R.string.focus_result_checked_in)
                            bonusTot > 0 -> stringResource(R.string.focus_result_bonus, o.earned, bonusTot)
                            else -> stringResource(R.string.focus_result_earned, o.earned)
                        }
                    } ?: stringResource(R.string.focus_result_finished)
                    s.stopwatch -> habit?.let { h ->
                        val r = com.earnd.app.domain.TimedHabit.stopwatchReward(h, FocusMath.elapsedMs(s, shownNow))
                        if (r == null) stringResource(R.string.focus_min_to_count, minSession)
                        else when (val expected = expectedFor(r)) {
                            null -> stringResource(R.string.focus_so_far, r)
                            else -> if (expected > 0) stringResource(R.string.focus_so_far, expected)
                            else if (day?.complete == true) stringResource(R.string.focus_already_counted) else ""
                        }
                    } ?: ""
                    s.taskId != null -> {
                        val tr = taskReward; val net = taskNet
                        if (tr == null || net == null) {
                            if (reward != null) stringResource(R.string.focus_when_done, reward) else stringResource(R.string.focus_of_total, total)
                        } else {
                            val expected = clampReward(minOf(reward ?: tr, (tr - net).coerceAtLeast(0)))
                            if (expected > 0) stringResource(R.string.focus_when_done, expected)
                            else stringResource(R.string.focus_already_counted)
                        }
                    }
                    else -> when (val expected = expectedFor(s.rewardMinutes)) {
                        null -> if (reward != null) stringResource(R.string.focus_when_done, reward) else stringResource(R.string.focus_of_total, total)
                        else -> when {
                            expected > 0 -> if (settings?.rewardMode == RewardMode.ALL_DONE)
                                stringResource(R.string.focus_when_done_bonus, expected)
                            else stringResource(R.string.focus_when_done, expected)
                            day?.complete == true -> stringResource(R.string.focus_already_counted)
                            settings?.rewardMode == RewardMode.ALL_DONE -> stringResource(R.string.focus_reward_all_done)
                            else -> stringResource(R.string.focus_of_total, total)
                        }
                    }
                }
                Text(
                    subline,
                    Modifier.padding(top = 4.dp, start = 4.dp, end = 4.dp).then(
                        if (done) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier,
                    ),
                    style = NumberStyle, color = Earnd.palette.secondary, textAlign = TextAlign.Center,
                )
            }
        }
        if (!s.stopwatch && !done && total > 0) {
            com.earnd.app.ui.theme.DrainRuler(
                ((FocusMath.remainingMs(s, shownNow) + 59_999L) / 60_000L).toInt(), total.toInt(),
                Modifier.padding(top = 8.dp),
            )
        }
        Spacer(Modifier.height(12.dp))
        if (!done) {
            TextButton(onClick = { showInfo = !showInfo }, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.focus_still_works), color = p.secondary)
            }
            if (showInfo) {
                Text(
                    stringResource(R.string.focus_still_works_body),
                    style = MaterialTheme.typography.bodySmall, color = p.muted, textAlign = TextAlign.Center,
                )
            }
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .toggleable(value = keepOn, role = Role.Switch) { onKeepOn(!keepOn) },
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(if (keepOn) stringResource(R.string.focus_screen_stays_on) else stringResource(R.string.focus_keep_screen_on), color = if (keepOn) p.amber else p.secondary)
            }
            if (s.stopwatch) {
                com.earnd.app.ui.theme.Button(
                    onClick = { if (FocusMath.elapsedMs(s, shownNow) / 60_000L < minSession) askFinish = true else onFinish() },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                        containerColor = p.amberFill, contentColor = p.onAmber,
                    ),
                ) { Text(stringResource(R.string.focus_finish)) }
            }
            TextButton(onClick = { onAskCancel(true) }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.focus_cancel), color = p.secondary) }
        }
        Spacer(Modifier.height(8.dp))
    }

    if (askFinish && !done) {
        AlertDialog(
            onDismissRequest = { askFinish = false },
            shape = RectangleShape,
            title = { Text(stringResource(R.string.focus_finish_early_title, minSession)) },
            text = { Text(stringResource(R.string.focus_finish_early_body, minSession)) },
            confirmButton = { TextButton(onClick = { askFinish = false; onFinish() }) { Text(stringResource(R.string.focus_finish_anyway)) } },
            dismissButton = { TextButton(onClick = { askFinish = false }) { Text(stringResource(R.string.focus_keep_going)) } },
        )
    }

    if (askCancel && !done && s.stopwatch) {
        AlertDialog(
            onDismissRequest = { onAskCancel(false) },
            shape = RectangleShape,
            title = { Text(stringResource(R.string.focus_stop_title)) },
            text = { Text(stringResource(R.string.focus_stop_stopwatch_body)) },
            confirmButton = { TextButton(onClick = { onAskCancel(false); onCancel() }) { Text(stringResource(R.string.focus_stop), color = p.text) } },
            dismissButton = { TextButton(onClick = { onAskCancel(false) }) { Text(stringResource(R.string.focus_keep_going)) } },
        )
    } else if (askCancel && !done) {
        AlertDialog(
            onDismissRequest = { onAskCancel(false) },
            shape = RectangleShape,
            title = { Text(stringResource(R.string.focus_stop_title)) },
            text = { Text(stringResource(R.string.focus_stop_body)) },
            confirmButton = { TextButton(onClick = { onAskCancel(false); onCancel() }) { Text(stringResource(R.string.focus_stop), color = p.text) } },
            dismissButton = { TextButton(onClick = { onAskCancel(false) }) { Text(stringResource(R.string.focus_keep_going), color = p.amber) } },
        )
    }
}
