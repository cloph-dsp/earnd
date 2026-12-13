package com.earnd.app.ui.common

import android.util.Log
import androidx.compose.material3.SnackbarHostState
import com.earnd.app.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Process-wide scope for UI-initiated writes, so a save is not cancelled when the user
 * navigates away from the screen that started it. Room moves its own work off the main thread.
 */
object UiScope : CoroutineScope by CoroutineScope(SupervisorJob() + uiExceptionHandler() + Dispatchers.Main.immediate)

/** Floor for every launchUi: a missed site logs instead of crashing (DEBUG builds rethrow after logging). User feedback is the overloads below, never this alone. */
internal fun uiExceptionHandler(
    log: (Throwable) -> Unit = { Log.e("Earnd", "UI write failed", it) },
    rethrowDebug: () -> Boolean = { BuildConfig.DEBUG },
): CoroutineExceptionHandler = CoroutineExceptionHandler { _, e ->
    if (e !is CancellationException) { runCatching { log(e) }; if (rethrowDebug()) throw e }
}

internal suspend fun runGuarded(block: suspend () -> Unit, onError: suspend (Throwable) -> Unit, log: (Throwable) -> Unit = { Log.e("Earnd", "UI write failed", it) }) {
    try { block() }
    catch (e: CancellationException) { throw e }
    catch (e: Throwable) {
        runCatching { log(e) }
        try { onError(e) }
        catch (ce: CancellationException) { throw ce }
        catch (oe: Throwable) { runCatching { log(oe) } }
    }
}

fun launchUi(block: suspend CoroutineScope.() -> Unit): Job = UiScope.launch(block = block)

/** Runs [block]; on failure logs once, then [onError] (snackbar/dialog). CancellationException is always rethrown, never shown. */
fun launchUi(block: suspend CoroutineScope.() -> Unit, onError: suspend (Throwable) -> Unit): Job =
    UiScope.launch { runGuarded({ block() }, onError) }

/** Snackbar sugar for screens already holding a host: [message] verbatim on any failure. */
fun launchUi(host: SnackbarHostState, message: String, block: suspend CoroutineScope.() -> Unit): Job =
    launchUi(block) { host.showSnackbar(message) }
