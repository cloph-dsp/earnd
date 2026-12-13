package com.earnd.app.ui.onboarding

import com.earnd.app.ui.theme.Earnd
import com.earnd.app.ui.theme.RowDivider
import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import com.earnd.app.ui.theme.QuietButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.earnd.app.R
import com.earnd.app.ServiceLocator
import com.earnd.app.ui.common.launchUi

/** Raw settings key: the user has seen (and refused) the notification dialog at least once. */
private const val NOTIF_DENIED_KEY = "ui.notifDenied"

/** Cards for each permission; re-checks status when the user returns from system settings. */
@Composable
fun PermissionCards(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    var asked by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { asked = ServiceLocator.settings.rawGet(NOTIF_DENIED_KEY) == "1" }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) tick++ }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        tick++
        asked = true
        launchUi { ServiceLocator.settings.rawPut(NOTIF_DENIED_KEY, "1") }
    }
    Column(modifier) {
        val perms = AppPermissions.all()
        perms.forEachIndexed { i, p ->
            val granted = remember(tick) { runCatching { p.granted(context) }.getOrDefault(false) }
            run {
                Column(Modifier.fillMaxWidth().padding(vertical = 10.dp).semantics(mergeDescendants = true) {}) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(if (p.optional) stringResource(R.string.onboarding_perm_optional, p.title) else stringResource(R.string.onboarding_perm_required, p.title), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                        if (granted) Text(stringResource(R.string.onboarding_perm_on), style = MaterialTheme.typography.labelMedium, color = Earnd.palette.amber) else Text(stringResource(R.string.onboarding_perm_off), style = MaterialTheme.typography.labelMedium, color = Earnd.palette.secondary)
                    }
                    Text(p.why, style = MaterialTheme.typography.bodySmall, color = Earnd.palette.secondary, modifier = Modifier.padding(top = 2.dp))
                    if (!granted) {
                        // Render time, so the label can tell the truth about where the tap lands.
                        val act = context.findActivity()
                        val permanentlyDenied = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && asked && act != null &&
                            !act.shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)
                        val openSettings = p.settingsIntent != null ||
                            (p.key == AppPermissions.NOTIFICATIONS && (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || permanentlyDenied))
                        QuietButton(onClick = {
                            val intentFn = p.settingsIntent
                            if (intentFn == null) {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    // After a second denial the OS stops showing the dialog: send the user to settings instead of a dead button.
                                    if (permanentlyDenied) context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
                                    else notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                } else {
                                    context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
                                }
                            } else {
                                runCatching { context.startActivity(intentFn(context)) }
                                    .onFailure { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))) }
                            }
                        }, modifier = Modifier.padding(top = 8.dp)) {
                            Text(stringResource(if (openSettings) R.string.onboarding_perm_open_settings else R.string.onboarding_perm_allow))
                        }
                    }
                }
            }
            if (i < perms.lastIndex) RowDivider()
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PermissionsScreen(onBack: () -> Unit) {
    Scaffold(topBar = {
        TopAppBar(title = { Text(stringResource(R.string.onboarding_permissions_title), style = com.earnd.app.ui.theme.ScreenTitleStyle) }, navigationIcon = {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.onboarding_back)) }
        })
    }) { pad ->
        Column(Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(16.dp)) {
            PermissionCards()
            Spacer(Modifier.height(16.dp))
            KeepAliveGuide()
        }
    }
}
