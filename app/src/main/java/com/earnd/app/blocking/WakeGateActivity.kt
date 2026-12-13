package com.earnd.app.blocking

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.lifecycleScope
import com.earnd.app.ServiceLocator
import com.earnd.app.domain.Clock
import com.earnd.app.domain.WakeDay
import com.earnd.app.ui.theme.EarndTheme
import kotlinx.coroutines.launch

/**
 * Full-screen morning gate. "Start the day" stamps the day (which un-mutes habit reminders and
 * anchors relative ones); "Not yet" just dismisses until the next unlock.
 */
class WakeGateActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ServiceLocator.init(applicationContext)
        enableEdgeToEdge()
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = dismiss()
        })
        setContent {
            EarndTheme {
                WakeGateScreen(
                    onStart = ::startDay,
                    onDismiss = ::dismiss,
                )
            }
        }
    }

    // The flag follows what is actually on screen: a gate started behind the keyguard, or one the
    // system paused, must not block the next unlock from asking again.
    override fun onResume() {
        super.onResume()
        WakeGate.setShowing(true)
    }

    override fun onPause() {
        WakeGate.setShowing(false)
        super.onPause()
    }

    override fun onDestroy() {
        WakeGate.setShowing(false)
        super.onDestroy()
    }

    // One exit at a time: a Back/dismiss racing the stamp must not cancel it mid-write.
    private var busy = false

    private fun startDay() {
        if (busy) return
        busy = true
        val clock: Clock = ServiceLocator.clock
        lifecycleScope.launch {
            try {
                ServiceLocator.settings.update { WakeDay.start(it, clock) }
            } finally {
                finish()
            }
        }
    }

    private fun dismiss() {
        if (busy) return
        finish()
    }
}
