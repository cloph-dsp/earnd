package com.earnd.app.ui.photo

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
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
    Box(Modifier.fillMaxSize()) {
        PhotoCaptureScreen(
            onCaptured = { path ->
                launchUi {
                    try {
                        ServiceLocator.habitService.checkIn(habitId, photoPath = path)
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) {
                        runCatching { ServiceLocator.photoStore.delete(path) }
                        snackbar.showSnackbar(context.getString(R.string.home_check_in_failed))
                        return@launchUi
                    }
                    onDone()
                }
            },
            onCancel = onDone,
        )
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = 72.dp))
    }
}
