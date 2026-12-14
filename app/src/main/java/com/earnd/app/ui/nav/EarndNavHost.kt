package com.earnd.app.ui.nav

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import com.earnd.app.R
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material.icons.outlined.Checklist
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.WbSunny
import androidx.compose.material3.Icon
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.unit.dp
import com.earnd.app.ui.theme.Earnd
import com.earnd.app.ui.theme.RowDivider
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.navArgument
import androidx.navigation.navDeepLink
import com.earnd.app.ui.apps.AppsScreen
import com.earnd.app.ui.habits.CheckInRoute
import com.earnd.app.ui.habits.HabitDetailScreen
import com.earnd.app.ui.habits.HabitEditScreen
import com.earnd.app.ui.habits.HabitsScreen
import com.earnd.app.ui.home.BankDetailScreen
import com.earnd.app.ui.home.TodayScreen
import com.earnd.app.ui.onboarding.OnboardingScreen
import com.earnd.app.ui.onboarding.PermissionsScreen
import com.earnd.app.ui.photo.PhotoCheckInRoute
import com.earnd.app.ui.settings.SettingsScreen
import com.earnd.app.ui.stats.StatsScreen
import com.earnd.app.ui.tasks.TaskEditScreen
import com.earnd.app.ui.tasks.TasksScreen

private data class Tab(val route: String, @StringRes val label: Int, val icon: ImageVector)

private val tabs = listOf(
    Tab(Routes.TODAY, R.string.home_tab_today, Icons.Outlined.WbSunny),
    Tab(Routes.HABITS, R.string.home_tab_habits, Icons.Outlined.Repeat),
    Tab(Routes.TASKS, R.string.home_tab_tasks, Icons.Outlined.Checklist),
    Tab(Routes.STATS, R.string.home_tab_stats, Icons.Outlined.BarChart),
    Tab(Routes.SETTINGS, R.string.home_tab_settings, Icons.Outlined.Settings),
)

@Composable
fun EarndNavHost(nav: NavHostController, startDestination: String) {
    val entry by nav.currentBackStackEntryAsState()
    val route = entry?.destination?.route
    Scaffold(
        bottomBar = {
            if (tabs.any { it.route == route }) {
                Column {
                // The bar is a surface boundary, not a list separator, so it takes the stronger hairline.
                HorizontalDivider(thickness = 1.dp, color = Earnd.palette.line)
                NavigationBar(containerColor = MaterialTheme.colorScheme.background, tonalElevation = 0.dp) {
                    // Five equal 72dp slots can't hold this font's words at 13sp ("Definições" needs
                    // 83dp), so the slots shrink to each word and share the free space instead of
                    // clipping it. Same label size, same words, still one 48dp+ target per tab.
                    Row(
                        Modifier.fillMaxWidth().align(Alignment.CenterVertically).selectableGroup(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        tabs.forEach { t ->
                            val selected = route == t.route
                            val tint = if (selected) Earnd.palette.text else Earnd.palette.muted
                            Column(
                                Modifier.widthIn(min = 48.dp)
                                    .selectable(selected = selected, role = Role.Tab) {
                                        nav.navigate(t.route) {
                                            popUpTo(nav.graph.findStartDestination().id) { saveState = true }
                                            launchSingleTop = true
                                            restoreState = true
                                        }
                                    }
                                    .padding(vertical = 8.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Icon(t.icon, contentDescription = null, tint = tint)
                                Spacer(Modifier.height(4.dp))
                                Text(stringResource(t.label), maxLines = 1, softWrap = false, style = MaterialTheme.typography.labelSmall, color = tint)
                            }
                        }
                    }
                }
                }
            }
        },
    ) { padding ->
        com.earnd.app.focus.FocusPickerHost()
        // The Scaffold above already applied the system bars; without this the inner screens' own
        // Scaffolds add the status-bar inset a second time and leave a dead band under it.
        NavHost(nav, startDestination = startDestination,
            modifier = Modifier.padding(padding).consumeWindowInsets(padding)) {
            val back: () -> Unit = { if (!nav.popBackStack()) nav.navigate(Routes.TODAY) }
            composable(Routes.ONBOARDING) {
                OnboardingScreen(onFinished = {
                    nav.navigate(Routes.TODAY) { popUpTo(Routes.ONBOARDING) { inclusive = true } }
                })
            }
            composable(Routes.PERMISSIONS) { PermissionsScreen(onBack = back) }
            composable(Routes.TODAY) {
                TodayScreen(
                    onOpenHabit = { nav.navigate(Routes.habitDetail(it)) },
                    onAddHabit = { nav.navigate(Routes.habitEdit()) },
                    onPhotoCheckIn = { nav.navigate(Routes.photo(it)) },
                    onOpenTask = { nav.navigate(Routes.taskEdit(it)) },
                    onOpenPermissions = { nav.navigate(Routes.PERMISSIONS) },
                    onOpenApps = { nav.navigate(Routes.APPS) },
                    onOpenBank = { nav.navigate(Routes.BANK) },
                )
            }
            composable(Routes.BANK) { BankDetailScreen(onBack = back) }
            composable(Routes.TASKS) {
                TasksScreen(onOpenTask = { nav.navigate(Routes.taskEdit(it)) }, onNewTask = { nav.navigate(Routes.taskEdit()) })
            }
            composable(Routes.STATS) { StatsScreen() }
            composable(Routes.SETTINGS) {
                SettingsScreen(
                    onOpenApps = { nav.navigate(Routes.APPS) },
                    onOpenPermissions = { nav.navigate(Routes.PERMISSIONS) },
                )
            }
            composable(Routes.APPS) { AppsScreen(onBack = back) }
            composable(Routes.HABITS) {
                HabitsScreen(
                    onOpenHabit = { nav.navigate(Routes.habitDetail(it)) },
                    onAddHabit = { nav.navigate(Routes.habitEdit()) },
                    onPhotoCheckIn = { nav.navigate(Routes.photo(it)) },
                )
            }
            composable(
                Routes.HABIT_EDIT,
                arguments = listOf(navArgument("id") { type = NavType.LongType; defaultValue = -1L }),
            ) { e -> HabitEditScreen(habitId = e.arguments?.getLong("id") ?: -1L, onDone = back) }
            composable(
                Routes.HABIT_DETAIL,
                arguments = listOf(navArgument("id") { type = NavType.LongType }),
            ) { e ->
                val id = e.arguments?.getLong("id") ?: -1L
                HabitDetailScreen(habitId = id, onBack = back, onEdit = { nav.navigate(Routes.habitEdit(id)) })
            }
            composable(
                Routes.TASK_EDIT,
                arguments = listOf(navArgument("id") { type = NavType.LongType; defaultValue = -1L }),
                deepLinks = listOf(
                    navDeepLink { uriPattern = Routes.DEEP_TASK },
                    navDeepLink { uriPattern = Routes.DEEP_ADD_TASK },
                ),
            ) { e ->
                TaskEditScreen(
                    taskId = e.arguments?.getLong("id") ?: -1L,
                    onDone = back,
                    onOpenTask = { nav.navigate(Routes.taskEdit(it)) },
                )
            }
            composable(
                Routes.CHECKIN,
                arguments = listOf(
                    navArgument("habitId") { type = NavType.LongType; defaultValue = -1L },
                    navArgument("ts") { type = NavType.LongType; defaultValue = -1L },
                ),
                deepLinks = listOf(navDeepLink { uriPattern = Routes.DEEP_CHECKIN }),
            ) { e ->
                val id = e.arguments?.getLong("habitId") ?: -1L
                CheckInRoute(
                    habitId = id,
                    ts = e.arguments?.getLong("ts") ?: -1L,
                    onNeedsPhoto = { nav.navigate(Routes.photo(id)) { popUpTo(Routes.CHECKIN) { inclusive = true } } },
                    onDone = back,
                )
            }
            composable(
                Routes.PHOTO,
                arguments = listOf(navArgument("habitId") { type = NavType.LongType }),
            ) { e -> PhotoCheckInRoute(habitId = e.arguments?.getLong("habitId") ?: -1L, onDone = back) }
        }
    }
}
