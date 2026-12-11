@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.omniagent.ai.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.omniagent.ai.AppContainer
import app.omniagent.ai.data.repo.McpServerInfo
import app.omniagent.ai.ui.components.AppTopBar
import app.omniagent.ai.ui.components.Chip
import app.omniagent.ai.ui.components.InfoCard
import app.omniagent.ai.ui.components.SectionTitle
import app.omniagent.ai.ui.containerViewModel
import app.omniagent.core.github.GitHubOAuth
import app.omniagent.core.mcp.McpTool
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class ConnectorsVm(val c: AppContainer) : ViewModel() {
    val settings = c.settings.settings
    val connectors = c.connectors.observeConnectors()
    var message by mutableStateOf<String?>(null)
    var error by mutableStateOf<String?>(null)
    var busy by mutableStateOf(false)
    var deviceCode by mutableStateOf<GitHubOAuth.DeviceCode?>(null)
    var mcpServers by mutableStateOf<List<McpServerInfo>>(emptyList())
    private var flowJob: Job? = null

    init { refreshMcp() }

    fun refreshMcp() { viewModelScope.launch { mcpServers = c.connectors.mcpServers() } }

    fun saveClientId(id: String) = viewModelScope.launch { c.settings.setGithubClientId(id) }

    fun startDeviceFlow() {
        flowJob?.cancel()
        flowJob = viewModelScope.launch {
            error = null; message = null
            try {
                val cid = c.settings.current().githubClientId
                val code = GitHubOAuth.requestDeviceCode(c.http, cid)
                deviceCode = code
                val tok = GitHubOAuth.awaitToken(c.http, cid, code)
                val user = c.connectors.connectGithub(tok.accessToken)
                deviceCode = null
                message = "GitHub confirmed the sign-in as ${user.login}."
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { deviceCode = null; error = e.message ?: "GitHub sign-in failed" }
        }
    }

    fun cancelDeviceFlow() { flowJob?.cancel(); deviceCode = null }

    fun connectToken(token: String) = viewModelScope.launch {
        busy = true; error = null; message = null
        try { val u = c.connectors.connectGithub(token); message = "GitHub confirmed the token for ${u.login}." + (u.scopes?.let { " Scopes: $it." } ?: "") }
        catch (e: Exception) { error = e.message ?: "Could not verify the token" }
        busy = false
    }

    fun disconnectGithub() = viewModelScope.launch { c.connectors.disconnectGithub(); message = "GitHub token deleted from this device." }

    fun saveSearch(provider: String, key: String, url: String) = viewModelScope.launch { c.connectors.saveSearch(provider, key.ifBlank { null }, url); message = "Saved. Press Test to verify it with a real search." }
    fun testSearch() = viewModelScope.launch {
        busy = true; error = null; message = null
        try { val n = c.connectors.testSearch(); message = "The search provider answered with $n result(s)." }
        catch (e: Exception) { error = e.message ?: "Search test failed" }
        busy = false
    }
    fun clearSearch() = viewModelScope.launch { c.connectors.clearSearch(); message = "Search key deleted." }

    fun addMcp(name: String, url: String, token: String) = viewModelScope.launch {
        busy = true; error = null; message = null
        try { val s = c.connectors.addMcp(name, url, token.ifBlank { null }); message = "Connected: ${s.tools.size} tools found. Review them below, then enable the server."; refreshMcp() }
        catch (e: Exception) { error = e.message ?: "Could not connect to the MCP server" }
        busy = false
    }
    fun setMcpEnabled(id: String, v: Boolean) = viewModelScope.launch { c.connectors.setMcpEnabled(id, v); refreshMcp() }
    fun removeMcp(id: String) = viewModelScope.launch { c.connectors.removeMcp(id); refreshMcp() }
}

@Composable
fun ConnectorsScreen(onBack: (() -> Unit)?) {
    val vm = containerViewModel { ConnectorsVm(it) }
    val s by vm.settings.collectAsState(initial = app.omniagent.ai.data.prefs.AppSettings())
    val connectors by vm.connectors.collectAsState(initial = emptyList())
    val perms by vm.c.permissions.settings.collectAsState()
    val ctx = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var token by remember { mutableStateOf("") }
    var clientId by remember(s.githubClientId) { mutableStateOf(s.githubClientId) }
    var provider by remember(s.searchProvider) { mutableStateOf(s.searchProvider) }
    var searchKey by remember { mutableStateOf("") }
    var searxng by remember(s.searxngUrl) { mutableStateOf(s.searxngUrl) }
    var addMcp by remember { mutableStateOf(false) }
    val githubOn = connectors.any { it.id == "github" }
    val webStatus = connectors.firstOrNull { it.id == "web_search" }

    Scaffold(topBar = { AppTopBar("Connectors", onBack) }) { pad ->
        Column(Modifier.padding(pad).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            vm.message?.let { InfoCard("Done", it) }
            vm.error?.let { InfoCard("Problem", it, isError = true) }

            SectionTitle("GitHub", Modifier.padding(0.dp))
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (githubOn) {
                        Text("Connected as ${s.githubLogin}", style = MaterialTheme.typography.titleMedium)
                        if (s.githubScopes.isNotBlank()) Text("Token scopes: ${s.githubScopes}", style = MaterialTheme.typography.bodySmall)
                        Text("The agent can read repositories freely and must ask you before it commits, opens pull requests, creates repositories or starts builds.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        OutlinedButton(onClick = { vm.disconnectGithub() }) { Text("Disconnect and delete token") }
                    } else {
                        Text("Sign in with GitHub (device flow)", style = MaterialTheme.typography.titleMedium)
                        Text("Needs the Client ID of a GitHub OAuth App you own, with \"Enable Device Flow\" ticked (see CONNECTORS.md). No client secret is used or stored.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        OutlinedTextField(clientId, { clientId = it; vm.saveClientId(it) }, label = { Text("OAuth App Client ID") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        val code = vm.deviceCode
                        if (code == null) Button(onClick = { vm.startDeviceFlow() }, enabled = clientId.isNotBlank()) { Text("Sign in with GitHub") }
                        else {
                            Text("1. Open github.com/login/device\n2. Enter this code:", style = MaterialTheme.typography.bodyMedium)
                            Text(code.userCode, style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.primary)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(onClick = { clipboard.setText(AnnotatedString(code.userCode)); ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(code.verificationUri))) }) { Text("Copy code & open GitHub") }
                                TextButton(onClick = { vm.cancelDeviceFlow() }) { Text("Cancel") }
                            }
                            Text("Waiting for you to approve…", style = MaterialTheme.typography.bodySmall)
                        }
                        Text("Or use a personal access token", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
                        Text("Create a fine-grained or classic token with repo and workflow access. It is verified with GitHub before it is saved.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        OutlinedTextField(token, { token = it }, label = { Text("Personal access token") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth())
                        Button(onClick = { vm.connectToken(token); token = "" }, enabled = token.isNotBlank() && !vm.busy) { Text("Verify and save") }
                    }
                }
            }

            SectionTitle("Web search", Modifier.padding(0.dp))
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(webStatus?.status ?: "Not configured", style = MaterialTheme.typography.bodyMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { listOf("brave" to "Brave Search", "tavily" to "Tavily", "searxng" to "SearXNG").forEach { (id, l) -> FilterChip(selected = provider == id, onClick = { provider = id }, label = { Text(l) }) } }
                    if (provider == "searxng") OutlinedTextField(searxng, { searxng = it }, label = { Text("SearXNG instance URL (json format enabled)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    else OutlinedTextField(searchKey, { searchKey = it }, label = { Text(if (webStatus != null) "API key (leave empty to keep the saved one)" else "API key") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                    Text("Searches go straight from this phone to the provider you choose. Results are cited and treated as untrusted data. Page fetching blocks private and local addresses.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { vm.saveSearch(provider, searchKey, searxng); searchKey = "" }) { Text("Save") }
                        OutlinedButton(onClick = { vm.testSearch() }, enabled = webStatus != null && !vm.busy) { Text("Test") }
                        if (webStatus != null) TextButton(onClick = { vm.clearSearch() }) { Text("Remove") }
                    }
                }
            }

            SectionTitle("Remote MCP servers", Modifier.padding(0.dp))
            Text("Connect a remote MCP server over HTTPS. You see its tools first; nothing runs until you enable the server and the tool. Tool output is treated as untrusted data and calls need your approval.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            vm.mcpServers.forEach { srv ->
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) { Text(srv.name, style = MaterialTheme.typography.titleMedium); Text(srv.url, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant); Text(srv.status, style = MaterialTheme.typography.bodySmall) }
                            Switch(srv.enabled, { vm.setMcpEnabled(srv.id, it) })
                        }
                        srv.tools.forEach { t ->
                            val toolName = McpTool.toolName(srv.id, t.name)
                            val on = perms[toolName]?.enabled == true
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) { Text(t.name, style = MaterialTheme.typography.labelLarge); if (t.description.isNotBlank()) Text(t.description.take(140), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                                Switch(on, { v -> vm.c.permissions.set(toolName, v, null) })
                            }
                        }
                        TextButton(onClick = { vm.removeMcp(srv.id) }) { Text("Remove server", color = MaterialTheme.colorScheme.error) }
                    }
                }
            }
            OutlinedButton(onClick = { addMcp = true }, enabled = !vm.busy) { Text(if (vm.busy) "Connecting…" else "Add MCP server") }
            Text("OAuth sign-in for MCP servers and server-initiated requests (sampling, elicitation) are not supported yet; use a bearer token if the server accepts one.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

            SectionTitle("Files from your device and Google Drive", Modifier.padding(0.dp))
            InfoCard("Through the system file picker", "Inside a project, use Files > Import. Android's picker also lists Google Drive and other document providers you have installed, so no Drive account access is requested by this app. A direct Google Drive API connector is not implemented.")

            SectionTitle("Not available", Modifier.padding(0.dp))
            InfoCard("Other connectors", "Slack, Notion, Google Calendar and similar services are not implemented and are not shown as working. Add them through a remote MCP server if the service offers one.")
            Spacer(Modifier.height(24.dp))
        }
    }
    if (addMcp) {
        var name by remember { mutableStateOf("") }; var url by remember { mutableStateOf("https://") }; var tok by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { addMcp = false }, title = { Text("Add MCP server") },
            text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true)
                OutlinedTextField(url, { url = it }, label = { Text("Server URL (https)") }, singleLine = true)
                OutlinedTextField(tok, { tok = it }, label = { Text("Bearer token (optional)") }, singleLine = true, visualTransformation = PasswordVisualTransformation())
            } },
            confirmButton = { TextButton(onClick = { vm.addMcp(name, url, tok); addMcp = false }) { Text("Connect") } },
            dismissButton = { TextButton(onClick = { addMcp = false }) { Text("Cancel") } },
        )
    }
}
