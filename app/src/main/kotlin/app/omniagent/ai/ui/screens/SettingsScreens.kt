@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.omniagent.ai.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.omniagent.ai.AppContainer
import app.omniagent.ai.data.prefs.AppSettings
import app.omniagent.ai.data.prefs.ThemeMode
import app.omniagent.ai.ui.components.AppTopBar
import app.omniagent.ai.ui.components.Chip
import app.omniagent.ai.ui.components.ConfirmDialog
import app.omniagent.ai.ui.components.InfoCard
import app.omniagent.ai.ui.components.LabeledRow
import app.omniagent.ai.ui.components.SectionTitle
import app.omniagent.ai.ui.containerViewModel
import app.omniagent.core.agent.PermissionResolver
import app.omniagent.core.agent.Tool
import app.omniagent.core.agent.ToolPolicy
import app.omniagent.core.agent.ToolRisk
import kotlinx.coroutines.launch

class SettingsVm(val c: AppContainer) : ViewModel() {
    val settings = c.settings.settings
    var deleted by mutableStateOf(false)
    fun theme(v: ThemeMode) = viewModelScope.launch { c.settings.setTheme(v) }
    fun agentMode(v: Boolean) = viewModelScope.launch { c.settings.setDefaultAgentMode(v) }
    fun maxIter(v: Int) = viewModelScope.launch { c.settings.setMaxIterations(v) }
    fun timeout(v: Int) = viewModelScope.launch { c.settings.setToolTimeoutSec(v) }
    fun toolMode(v: String) = viewModelScope.launch { c.settings.setToolMode(v) }
    fun instructions(v: String) = viewModelScope.launch { c.settings.setCustomInstructions(v) }
    fun temperature(v: String) = viewModelScope.launch { c.settings.setTemperature(v) }
    fun maxOut(v: Int) = viewModelScope.launch { c.settings.setMaxOutputTokens(v) }
    fun deleteAll() = viewModelScope.launch { c.deleteAllData(); deleted = true }
}

@Composable
fun SettingsScreen(onProviders: () -> Unit, onPermissions: () -> Unit, onUsage: () -> Unit, onActivity: () -> Unit, onPrivacy: () -> Unit, onAbout: () -> Unit, onCouncil: () -> Unit) {
    val vm = containerViewModel { SettingsVm(it) }
    val s by vm.settings.collectAsState(initial = AppSettings())
    var instr by remember(s.customInstructions) { mutableStateOf(s.customInstructions) }
    var temp by remember(s.temperature) { mutableStateOf(s.temperature) }
    var maxOut by remember(s.maxOutputTokens) { mutableStateOf(if (s.maxOutputTokens > 0) s.maxOutputTokens.toString() else "") }
    var confirmDelete by remember { mutableStateOf(false) }

    Scaffold(topBar = { AppTopBar("Settings") }) { pad ->
        Column(Modifier.padding(pad).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (vm.deleted) InfoCard("Deleted", "All chats, projects, keys, tokens and settings were removed from this device. Nothing was sent anywhere. Keys saved with a provider are not revoked by this: revoke them on the provider's site if you want them dead.")

            SectionTitle("Models and tools")
            NavRow("Providers and models", "Add keys, test connections, pick models", onProviders)
            NavRow("Tool permissions", "Choose which tools the agent may use and when it must ask", onPermissions)
            NavRow("AI Council", "Groups of models that work on one task together", onCouncil)
            NavRow("Agent activity", "Task history and tool calls", onActivity)
            NavRow("Usage", "Tokens and cost the providers reported", onUsage)

            SectionTitle("Appearance")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ThemeMode.entries.forEach { m -> FilterChip(selected = s.theme == m, onClick = { vm.theme(m) }, label = { Text(m.name.lowercase().replaceFirstChar { it.uppercase() }) }) }
            }

            SectionTitle("Agent")
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) { Text("Agent mode for new chats"); Text("Lets the model plan and call tools. Needs a model that supports tools, or the JSON fallback.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        Switch(s.defaultAgentMode, { vm.agentMode(it) })
                    }
                    Text("Max steps per task: ${s.maxIterations}")
                    Slider(s.maxIterations.toFloat(), { vm.maxIter(it.toInt()) }, valueRange = 1f..40f, steps = 38)
                    Text("Tool timeout: ${s.toolTimeoutSec}s")
                    Slider(s.toolTimeoutSec.toFloat(), { vm.timeout((it / 5).toInt() * 5) }, valueRange = 5f..300f)
                    Text("Tool calling")
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("AUTO" to "Auto", "NATIVE" to "Native only", "STRUCTURED" to "JSON fallback").forEach { (id, l) -> FilterChip(selected = s.toolMode == id, onClick = { vm.toolMode(id) }, label = { Text(l) }) }
                    }
                    Text("Auto uses the provider's native tool calling and switches to strict JSON only if the model rejects tools. Model text is never run as a command.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            SectionTitle("Generation")
            OutlinedTextField(temp, { temp = it; vm.temperature(it) }, label = { Text("Temperature (empty = provider default)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(maxOut, { v -> maxOut = v.filter { it.isDigit() }; vm.maxOut(maxOut.toIntOrNull() ?: 0) }, label = { Text("Max output tokens (empty = provider default)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(instr, { instr = it; vm.instructions(it) }, label = { Text("Custom instructions (sent with every chat)") }, minLines = 3, maxLines = 8, modifier = Modifier.fillMaxWidth())

            SectionTitle("Privacy and data")
            NavRow("How your data and keys are handled", "Storage, encryption, what leaves the phone", onPrivacy)
            OutlinedButton(onClick = { confirmDelete = true }) { Text("Delete all data on this device", color = MaterialTheme.colorScheme.error) }
            NavRow("About", "Version, open-source notices, honest limits", onAbout)
            Spacer(Modifier.height(24.dp))
        }
    }
    if (confirmDelete) ConfirmDialog("Delete everything?", "Chats, projects, files, provider keys, tokens and settings are erased from this device. This cannot be undone.", "Delete all", { confirmDelete = false; vm.deleteAll() }, { confirmDelete = false }, destructive = true)
}

@Composable
private fun NavRow(title: String, sub: String, onClick: () -> Unit) {
    Card(Modifier.fillMaxWidth().clickable(onClick = onClick), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.padding(14.dp)) { Text(title, style = MaterialTheme.typography.titleMedium); Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

// ---- Tool permission manager -------------------------------------------------------------------------------------

class PermissionsVm(val c: AppContainer) : ViewModel() {
    var tools by mutableStateOf<List<Tool>>(emptyList())
    val settings = c.permissions.settings
    init { viewModelScope.launch { tools = c.connectors.tools() } }
}

@Composable
fun PermissionsScreen(onBack: () -> Unit) {
    val vm = containerViewModel { PermissionsVm(it) }
    val st by vm.settings.collectAsState()
    var confirmReset by remember { mutableStateOf(false) }
    val byRisk = vm.tools.groupBy { it.meta.risk }

    Scaffold(topBar = { AppTopBar("Tool permissions", onBack) }) { pad ->
        Column(Modifier.padding(pad).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            InfoCard("How approvals work", "Read-only tools run freely. Tools that change your project can be set to ask. External tools (GitHub writes, web, MCP) always ask unless you disable them, and after the agent reads web pages, repositories or MCP output they ask again every time, because that content may contain instructions meant to trick the agent.")
            listOf(ToolRisk.READ to "Read-only", ToolRisk.WORKSPACE_WRITE to "Changes your project", ToolRisk.EXTERNAL to "External or consequential").forEach { (risk, label) ->
                val list = byRisk[risk].orEmpty()
                SectionTitle(label)
                if (list.isEmpty()) Text("No tools in this group right now.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                list.forEach { t ->
                    val m = t.meta
                    val setting = st[m.name]
                    val enabled = PermissionResolver.isEnabled(m, setting)
                    val policy = PermissionResolver.effectivePolicy(m, setting)
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(m.title, style = MaterialTheme.typography.titleSmall)
                                    Text(m.name, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Switch(enabled, { vm.c.permissions.set(m.name, it, setting?.policy) })
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                if (m.destructive) Chip("destructive", color = MaterialTheme.colorScheme.errorContainer, content = MaterialTheme.colorScheme.onErrorContainer)
                                if (m.untrustedOutput) Chip("untrusted output")
                                if (!m.canAutoApprove) Chip("always asks")
                            }
                            if (enabled) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                FilterChip(selected = policy == ToolPolicy.ASK, onClick = { vm.c.permissions.set(m.name, true, ToolPolicy.ASK) }, label = { Text("Ask") })
                                if (m.canAutoApprove) FilterChip(selected = policy == ToolPolicy.ALLOW, onClick = { vm.c.permissions.set(m.name, true, ToolPolicy.ALLOW) }, label = { Text("Allow") })
                                FilterChip(selected = policy == ToolPolicy.DENY, onClick = { vm.c.permissions.set(m.name, true, ToolPolicy.DENY) }, label = { Text("Deny") })
                            }
                        }
                    }
                }
            }
            OutlinedButton(onClick = { confirmReset = true }) { Text("Revoke all custom choices (back to defaults)") }
            Spacer(Modifier.height(24.dp))
        }
    }
    if (confirmReset) ConfirmDialog("Reset permissions?", "Every tool returns to its default enabled state and approval policy.", "Reset", { confirmReset = false; vm.c.permissions.resetAll() }, { confirmReset = false })
}

// ---- Privacy and About -------------------------------------------------------------------------------------------

@Composable
fun PrivacyScreen(onBack: () -> Unit) {
    Scaffold(topBar = { AppTopBar("Privacy and keys", onBack) }) { pad ->
        Column(Modifier.padding(pad).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            InfoCard("No analytics, no accounts", "This app has no analytics, advertising or crash-reporting SDK and no server of its own. The only network traffic is what you set up: your chosen AI providers, GitHub, your search provider and MCP servers you add.")
            InfoCard("Where keys are stored", "API keys and tokens are encrypted with an AES-256-GCM key held in the Android Keystore and stored in the app's private storage. They are masked in the UI and never written to logs, chats or exports. Android backup is switched off for this app.")
            InfoCard("Limits you should know", "On a rooted or compromised device, or with malware that has accessibility or screen access, Keystore protection can be bypassed and keys can be exposed. Use keys with spending limits, revoke them if the phone is lost, and do not use this app on a device you do not trust. Anything you send to a provider is governed by that provider's own terms.")
            InfoCard("What the agent can and cannot do", "The agent works only on files inside the app's private workspace and through the connectors you enable. It has no shell, does not run generated code on the phone and cannot touch other apps or storage. Builds happen remotely in GitHub Actions after you approve the push and the workflow.")
            InfoCard("Deleting data", "Settings > Delete all data erases chats, projects, keys, tokens and settings from this device. It cannot revoke keys at the provider; do that on their site.")
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
fun AboutScreen(onBack: () -> Unit) {
    Scaffold(topBar = { AppTopBar("About", onBack) }) { pad ->
        Column(Modifier.padding(pad).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("OmniAgent AI", style = MaterialTheme.typography.headlineSmall)
            Text("One AI workspace. Your models. Your tools. Your projects.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            LabeledRow("Version", app.omniagent.ai.BuildConfig.VERSION_NAME)
            HorizontalDivider()
            InfoCard("Working name", "OmniAgent AI is a temporary name. The app is independent and uses no third-party brand assets.")
            InfoCard("Code editor", "The editor is a custom Compose component written for this app (tabs, line numbers, undo/redo, find and replace, syntax colours for common languages). It is not a third-party editor library, so expect fewer features than a desktop editor.")
            InfoCard("Not implemented", "Direct Google Drive API access, OAuth sign-in for MCP servers, MCP sampling and elicitation, background execution while the app is closed, on-device builds.")
            InfoCard("Open-source libraries", "Jetpack Compose, Room, DataStore, OkHttp, kotlinx.coroutines and kotlinx.serialization, all under the Apache License 2.0.")
            Spacer(Modifier.height(24.dp))
        }
    }
}
