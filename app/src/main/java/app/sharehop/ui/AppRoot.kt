package app.sharehop.ui

import android.Manifest
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import app.sharehop.data.settings.AppSettings
import app.sharehop.data.settings.SettingsRepository
import app.sharehop.data.transfer.ConflictCoordinator
import app.sharehop.data.transfer.PendingConflict
import app.sharehop.transfer.Conflict
import app.sharehop.transfer.ConflictAction
import app.sharehop.transfer.ConflictDecision
import app.sharehop.ui.browser.BrowserScreen
import app.sharehop.ui.browser.encodeArg
import app.sharehop.ui.common.formatDate
import app.sharehop.ui.common.formatSize
import app.sharehop.ui.home.FilesScreen
import app.sharehop.ui.home.HomeScreen
import app.sharehop.ui.network.NetworkScreen
import app.sharehop.ui.network.ServerEditScreen
import app.sharehop.ui.settings.SettingsScreen
import app.sharehop.ui.theme.ShareHopTheme
import app.sharehop.ui.transfers.TransfersScreen
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

@HiltViewModel
class AppViewModel @Inject constructor(settings: SettingsRepository, val conflicts: ConflictCoordinator) : ViewModel() {
    val settings = settings.settings
}

private data class Tab(val route: String, val label: String, val icon: androidx.compose.ui.graphics.vector.ImageVector)
private val TABS = listOf(
    Tab("home", "Home", Icons.Default.Home), Tab("files", "Files", Icons.Default.Folder), Tab("network", "Network", Icons.Default.Lan),
    Tab("transfers", "Transfers", Icons.Default.SwapVert), Tab("settings", "Settings", Icons.Default.Settings),
)

fun browseRoute(fsId: String, dirId: String, title: String) = "browse/${Uri.encode(fsId)}/${encodeArg(dirId)}/${encodeArg(title)}"

@Composable
fun AppRoot(vm: AppViewModel = hiltViewModel()) {
    val settings by vm.settings.collectAsStateWithLifecycle(AppSettings())
    val pending by vm.conflicts.pending.collectAsStateWithLifecycle()
    ShareHopTheme(settings.theme, settings.dynamicColor) {
        val nav = rememberNavController()
        val entry by nav.currentBackStackEntryAsState()
        val route = entry?.destination?.route.orEmpty()
        val notif = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
        LaunchedEffect(Unit) { if (Build.VERSION.SDK_INT >= 33) notif.launch(Manifest.permission.POST_NOTIFICATIONS) }

        val open: (String, String, String) -> Unit = { f, d, t -> nav.navigate(browseRoute(f, d, t)) }
        Scaffold(bottomBar = {
            if (TABS.any { it.route == route }) NavigationBar {
                TABS.forEach { t ->
                    NavigationBarItem(
                        selected = route == t.route, icon = { Icon(t.icon, null) }, label = { Text(t.label) },
                        onClick = { nav.navigate(t.route) { popUpTo("home") { saveState = true }; launchSingleTop = true; restoreState = true } },
                    )
                }
            }
        }) { pad ->
            NavHost(nav, "home", Modifier.padding(bottom = pad.calculateBottomPadding())) {
                composable("home") { HomeScreen(open, { nav.navigate("server/0") }, { nav.navigate("transfers") }) }
                composable("files") { FilesScreen(open) }
                composable("network") { NetworkScreen(open) { nav.navigate("server/$it") } }
                composable("transfers") { TransfersScreen() }
                composable("settings") { SettingsScreen() }
                composable("server/{id}", listOf(navArgument("id") { type = NavType.LongType })) { ServerEditScreen { nav.popBackStack() } }
                composable("browse/{fs}/{dir}/{title}") { BrowserScreen(onBack = { nav.popBackStack() }, onOpenDir = open) }
            }
        }
        pending?.let { p -> ConflictDialog(p.conflict) { vm.conflicts.answer(p, it) } }
    }
}

/** Stateless so it can be UI-tested without Hilt. */
@Composable
fun ConflictDialog(c: Conflict, onDecision: (ConflictDecision) -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var all by remember(c.itemId) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = {}, title = { Text("“${c.name}” already exists") },
        text = {
            Column {
                Text("New: ${formatSize(ctx, c.source.size)}  ${formatDate(c.source.modifiedMillis)}")
                Text("Existing: ${formatSize(ctx, c.existing.size)}  ${formatDate(c.existing.modifiedMillis)}")
                Row(androidx.compose.ui.Modifier.padding(top = 8.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Checkbox(all, { all = it }); Text("Apply to all remaining conflicts")
                }
            }
        },
        confirmButton = {
            Column(horizontalAlignment = androidx.compose.ui.Alignment.End) {
                TextButton(onClick = { onDecision(ConflictDecision(ConflictAction.OVERWRITE, all)) }) { Text("Replace") }
                TextButton(onClick = { onDecision(ConflictDecision(ConflictAction.RENAME, all)) }) { Text("Keep both") }
                TextButton(onClick = { onDecision(ConflictDecision(ConflictAction.SKIP, all)) }) { Text("Skip") }
            }
        },
        dismissButton = { TextButton(onClick = { onDecision(ConflictDecision(ConflictAction.SKIP, false, cancelJob = true)) }) { Text("Cancel transfer") } },
    )
}
