package com.earnd.app.ui

import android.content.Intent
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import com.earnd.app.ServiceLocator
import com.earnd.app.domain.DateTimeFormats
import com.earnd.app.ui.common.UiFormats
import com.earnd.app.domain.today
import com.earnd.app.ui.apps.PendingRuleChanges
import com.earnd.app.ui.nav.EarndNavHost
import com.earnd.app.ui.nav.Routes
import com.earnd.app.ui.onboarding.Onboarding
import com.earnd.app.ui.theme.EarndTheme
import com.earnd.app.ui.theme.isDark
import com.earnd.app.data.entity.ThemeMode
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember

class MainActivity : ComponentActivity() {
    private var nav: NavHostController? = null
    private var pendingLink: Intent? = null          // launch intent, until the NavHost exists; a uiMode/density recreate drops it

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) pendingLink = intent
        enableEdgeToEdge()
        setContent {
            val settings by remember { ServiceLocator.settings.settings }.collectAsState(initial = null)
            val ctx = androidx.compose.ui.platform.LocalContext.current
            androidx.compose.runtime.SideEffect {
                settings?.let { s ->
                    UiFormats.apply(DateTimeFormats(s.dateFormat, s.timeFormat, android.text.format.DateFormat.is24HourFormat(ctx)))
                }
            }
            EarndTheme(darkTheme = (settings?.themeMode ?: ThemeMode.SYSTEM).isDark()) {
                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                    val start by produceState<String?>(null) {
                        value = if (Onboarding.isDone()) Routes.TODAY else Routes.ONBOARDING
                    }
                    LaunchedEffect(Unit) { housekeeping() }
                    start?.let { s ->
                        val controller = rememberNavController()
                        LaunchedEffect(controller) {
                            nav = controller
                            pendingLink?.let { link -> pendingLink = null; controller.handleDeepLink(link) }
                        }
                        EarndNavHost(controller, s)
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (nav == null) pendingLink = intent else nav?.handleDeepLink(intent)
    }

    /** Light upkeep whenever the UI opens: period reset, recurring roll-forward, queued changes. */
    private suspend fun housekeeping() {
        val sl = ServiceLocator
        runCatching { sl.timeBank.resetIfPeriodRolled() }.onFailure { Log.e("Earnd", "resetIfPeriodRolled failed", it) }
        runCatching { sl.taskService.rollForward(sl.clock.today()) }.onFailure { Log.e("Earnd", "rollForward failed", it) }
        runCatching { sl.settings.applyDueWeakening(sl.clock.now()) }.onFailure { Log.e("Earnd", "applyDueWeakening failed", it) }
        runCatching { PendingRuleChanges.applyDue(sl.clock.now()) }.onFailure { Log.e("Earnd", "PendingRuleChanges.applyDue failed", it) }
    }
}
