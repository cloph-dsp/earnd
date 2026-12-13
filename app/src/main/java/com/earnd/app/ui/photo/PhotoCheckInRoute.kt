package com.earnd.app.ui.photo

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.earnd.app.R
import com.earnd.app.ServiceLocator
import com.earnd.app.photo.PhotoCaptureScreen
import com.earnd.app.ui.common.launchUi
import kotlinx.coroutines.CancellationException

/** Photo-required check-in: the photo module captures, we record the check-in with its path. */
@Composable
fun PhotoCheckInRoute(habitId: Long, onDone: () -> Unit) {
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    var settling by remember { mutableStateOf(false) }
    BackHandler(enabled = settling) { }
    Box(Modifier.fillMaxSize()) {
        PhotoCaptureScreen(
            onCaptured = { path ->
                if (settling) { runCatching { ServiceLocator.photoStore.delete(path) }; return@PhotoCaptureScreen }
                settling = true
                launchUi {
                    try {
                        ServiceLocator.habitService.checkIn(habitId, photoPath = path)
                        settling = false
                        onDone()
                    } catch (e: CancellationException) { settling = false; throw e }
                    catch (e: Exception) {
                        runCatching { ServiceLocator.photoStore.delete(path) }
                        settling = false // failure is final (file deleted) - re-Take allowed during snackbar
                        snackbar.showSnackbar(context.getString(R.string.home_check_in_failed))
                    }
                }
            },
            onCancel = { if (!settling) onDone() },
            captureEnabled = !settling,
        )
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = 72.dp))
    }
}
