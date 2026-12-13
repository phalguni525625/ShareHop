package app.sharehop.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.sharehop.data.settings.AppSettings
import app.sharehop.data.settings.SettingsRepository
import app.sharehop.data.settings.ThemeMode
import app.sharehop.transfer.ConflictPolicy
import app.sharehop.ui.common.SectionTitle
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(private val repo: SettingsRepository) : ViewModel() {
    val settings = repo.settings
    fun update(f: (AppSettings) -> AppSettings) { viewModelScope.launch { repo.update(f) } }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(vm: SettingsViewModel = hiltViewModel()) {
    val s by vm.settings.collectAsStateWithLifecycle(AppSettings())
    Scaffold(topBar = { TopAppBar(title = { Text("Settings") }) }) { pad ->
        Column(Modifier.padding(pad).verticalScroll(rememberScrollState())) {
            SectionTitle("Appearance")
            Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ThemeMode.values().forEach { m -> FilterChip(s.theme == m, { vm.update { it.copy(theme = m) } }, { Text(m.name.lowercase().replaceFirstChar(Char::uppercase)) }) }
            }
            SwitchRow("Dynamic colors (Android 12+)", s.dynamicColor) { v -> vm.update { it.copy(dynamicColor = v) } }
            SwitchRow("Grid view by default", s.gridView) { v -> vm.update { it.copy(gridView = v) } }
            SwitchRow("Show hidden files", s.showHidden) { v -> vm.update { it.copy(showHidden = v) } }

            SectionTitle("Transfers")
            Text("Parallel files: ${s.concurrency}", Modifier.padding(horizontal = 16.dp))
            Slider(s.concurrency.toFloat(), { v -> vm.update { it.copy(concurrency = v.toInt()) } }, valueRange = 1f..4f, steps = 2, modifier = Modifier.padding(horizontal = 16.dp))
            Text("Buffer size: ${s.bufferKiB} KiB", Modifier.padding(horizontal = 16.dp))
            Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(64, 128, 256, 512, 1024).forEach { k -> FilterChip(s.bufferKiB == k, { vm.update { it.copy(bufferKiB = k) } }, { Text(if (k >= 1024) "1 MiB" else "$k K") }) }
            }
            Text("Defaults suit budget phones. Measure before changing: see docs/BENCHMARKING.md.", Modifier.padding(16.dp, 4.dp), style = MaterialTheme.typography.bodySmall)
            SwitchRow("Verify with SHA-256 after copy (slower, re-reads the destination)", s.verifyChecksum) { v -> vm.update { it.copy(verifyChecksum = v) } }
            Text("When a file already exists", Modifier.padding(16.dp, 8.dp, 16.dp, 0.dp))
            Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ConflictPolicy.values().forEach { p -> FilterChip(s.defaultPolicy == p, { vm.update { it.copy(defaultPolicy = p) } }, { Text(p.name.lowercase().replaceFirstChar(Char::uppercase)) }) }
            }

            SectionTitle("Security & privacy")
            Text("Passwords are encrypted with a key in the Android Keystore and are never written to logs or backups. The app has no analytics, ads or accounts. Only SMB2/SMB3 is used; SMB1 is not supported. Never expose an SMB server directly to the internet.", Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
            SectionTitle("About")
            Text("ShareHop 0.1.0 (pre-release, not yet verified on devices). Open source under Apache-2.0.", Modifier.padding(16.dp, 0.dp, 16.dp, 8.dp), style = MaterialTheme.typography.bodySmall)
            val ctx = androidx.compose.ui.platform.LocalContext.current
            var showLicenses by remember { mutableStateOf(false) }
            TextButton(onClick = { showLicenses = true }, modifier = Modifier.padding(horizontal = 8.dp)) { Text("Open-source licences") }
            Spacer(Modifier.height(24.dp))
            if (showLicenses) {
                // Apache-2.0 / MIT redistribution terms require shipping these notices with the app.
                val text = remember { runCatching { ctx.assets.open("third_party_licenses.txt").bufferedReader().use { it.readText() } }.getOrDefault("Licence file missing from this build.") }
                AlertDialog(
                    onDismissRequest = { showLicenses = false }, confirmButton = { TextButton(onClick = { showLicenses = false }) { Text("Close") } },
                    title = { Text("Open-source licences") },
                    text = { Column(Modifier.verticalScroll(rememberScrollState())) { Text(text, style = MaterialTheme.typography.bodySmall) } },
                )
            }
        }
    }
}

@Composable
private fun SwitchRow(label: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f)); Switch(value, onChange)
    }
}
