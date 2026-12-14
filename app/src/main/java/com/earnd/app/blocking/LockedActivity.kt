package com.earnd.app.blocking

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.earnd.app.ServiceLocator
import com.earnd.app.domain.BlockCause
import com.earnd.app.widgets.WidgetLinks
import com.earnd.app.ui.theme.EarndTheme
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * Full-screen lock shown over a leisure app or site. Leaving it always goes home,
 * never back into the blocked app.
 */
class LockedActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ServiceLocator.init(applicationContext)
        enableEdgeToEdge()
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = goHome()
        })
        render()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        render()
    }

    private fun render() {
        val cause = intent.getStringExtra(EXTRA_CAUSE)
            ?.let { runCatching { BlockCause.valueOf(it) }.getOrNull() } ?: BlockCause.NO_BALANCE
        val target = intent.getStringExtra(EXTRA_HOST) ?: appLabel(intent.getStringExtra(EXTRA_PKG))
        val until = intent.getLongExtra(EXTRA_UNTIL, 0L).takeIf { it > 0 }?.let(::formatTime)
        val gateKey = intent.getStringExtra(EXTRA_KEY)
        val rate = intent.getIntExtra(EXTRA_RATE, 100)
        val gate = if (cause == BlockCause.CONFIRM) GateInfo(rate) else null
        setContent {
            EarndTheme {
                // Activity-scoped: one VM per lock showing, so the attempt counter is hit once even if the cause changes.
                val vm: LockedViewModel = viewModel { LockedViewModel(cause) }
                // The frame that paints `cause` is the frame that tells the VM, so its policy matches.
                SideEffect { vm.onCauseChanged(cause) }
                val ui by vm.ui.collectAsStateWithLifecycle()
                val message by vm.message.collectAsStateWithLifecycle()
                val unlocked by vm.unlocked.collectAsStateWithLifecycle()
                LaunchedEffect(unlocked) { if (unlocked) finish() }
                LockedScreen(
                    cause = cause, target = target, until = until, ui = ui, message = message,
                    onCheckIn = { item ->
                        if (item.needsApp) openInApp(WidgetLinks.checkIn(this, item.day.habit.id))
                        else vm.checkIn(item.day.habit.id)
                    },
                    onTask = { vm.completeTask(it.id) },
                    onStartSession = vm::startSession,
                    onGrace = vm::startGrace,
                    onHome = ::goHome,
                    onStartDay = vm::startDay,
                    gate = gate,
                    onOpen = {
                        // The leisure app is still underneath; it counts from now, and again for 2 min after leaving it.
                        gateKey?.let { ServiceLocator.grants.grant(it, ServiceLocator.clock.now()) }
                        finish()
                    },
                )
            }
        }
    }

    private fun openInApp(i: Intent) {
        startActivity(i)
        finish()
    }

    private fun goHome() {
        startActivity(WidgetLinks.deviceHome())
        finish()
    }

    private fun appLabel(pkg: String?): String {
        pkg ?: return ""
        return runCatching {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
        }.getOrDefault(pkg)
    }

    private fun formatTime(at: Long): String =
        com.earnd.app.domain.DateTimeFormats.current.formatTime(at, ServiceLocator.clock.zone())

    companion object {
        private const val EXTRA_PKG = "com.earnd.app.blocking.PKG"
        private const val EXTRA_HOST = "com.earnd.app.blocking.HOST"
        private const val EXTRA_CAUSE = "com.earnd.app.blocking.CAUSE"
        private const val EXTRA_UNTIL = "com.earnd.app.blocking.UNTIL"
        private const val EXTRA_KEY = "com.earnd.app.blocking.KEY"
        private const val EXTRA_RATE = "com.earnd.app.blocking.RATE"

        /** Confirmation before a metered leisure app starts counting. [key] is the rule key the grant is for. */
        fun gateIntent(context: Context, pkg: String, host: String?, key: String, ratePct: Int): Intent =
            intent(context, pkg, host, BlockCause.CONFIRM, null)
                .putExtra(EXTRA_KEY, key).putExtra(EXTRA_RATE, ratePct)

        fun intent(context: Context, pkg: String, host: String?, cause: BlockCause, until: Long?): Intent =
            Intent(context, LockedActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
                .putExtra(EXTRA_PKG, pkg)
                .putExtra(EXTRA_HOST, host)
                .putExtra(EXTRA_CAUSE, cause.name)
                .putExtra(EXTRA_UNTIL, until ?: 0L)
    }
}
