@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.omniagent.ai.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.omniagent.ai.AppContainer
import app.omniagent.ai.data.db.ModelEntity
import app.omniagent.ai.data.db.ProviderEntity
import app.omniagent.ai.data.toTri
import app.omniagent.ai.ui.components.AppTopBar
import app.omniagent.ai.ui.components.Chip
import app.omniagent.ai.ui.components.ConfirmDialog
import app.omniagent.ai.ui.components.EmptyState
import app.omniagent.ai.ui.components.InfoCard
import app.omniagent.ai.ui.components.SectionTitle
import app.omniagent.ai.ui.containerViewModel
import app.omniagent.ai.ui.formatTime
import app.omniagent.core.json.Jx
import app.omniagent.core.provider.ConnectionTestResult
import app.omniagent.core.provider.ProviderConfig
import app.omniagent.core.provider.ProviderPreset
import app.omniagent.core.provider.ProviderPresets
import app.omniagent.core.provider.Protocols
import app.omniagent.core.provider.Tri
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import java.util.UUID

// ---- list ------------------------------------------------------------------------------------------------------

class ProvidersVm(private val c: AppContainer) : ViewModel() {
    val providers: StateFlow<List<ProviderEntity>?> = c.providers.observeProviders().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    fun setDefault(id: String) = viewModelScope.launch { c.providers.setDefault(id) }
    fun setEnabled(id: String, v: Boolean) = viewModelScope.launch { c.providers.setEnabled(id, v) }
    fun delete(id: String) = viewModelScope.launch { c.providers.delete(id) }
    fun masked(id: String) = c.providers.maskedKey(id)
}

@Composable
fun ProvidersScreen(onBack: () -> Unit, onAdd: () -> Unit, onEdit: (String) -> Unit, onModels: (String) -> Unit) {
    val vm = containerViewModel { ProvidersVm(it) }
    val list by vm.providers.collectAsState()
    var deleting by remember { mutableStateOf<ProviderEntity?>(null) }
    Scaffold(
        topBar = { AppTopBar("AI providers", onBack) },
        floatingActionButton = { ExtendedFloatingActionButton(onClick = onAdd, icon = { Icon(Icons.Filled.Add, null) }, text = { Text("Add provider") }) },
    ) { pad ->
        val l = list
        if (l != null && l.isEmpty()) {
            Column(Modifier.padding(pad)) {
                EmptyState(Icons.Filled.Cloud, "No provider yet", "Bring your own key: NVIDIA NIM, OpenRouter, OpenAI, Gemini, Anthropic or any compatible endpoint. Keys stay on this device, encrypted.")
            }
        } else LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(l ?: emptyList(), key = { it.id }) { p ->
                Card(Modifier.fillMaxWidth().clickable { onEdit(p.id) }, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(p.name, style = MaterialTheme.typography.titleMedium)
                                Text(p.baseUrl, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (p.isDefault) Chip("Default", color = MaterialTheme.colorScheme.primaryContainer, content = MaterialTheme.colorScheme.onPrimaryContainer)
                            Switch(p.enabled, { vm.setEnabled(p.id, it) }, modifier = Modifier.padding(start = 8.dp))
                        }
                        if (!p.enabled) Text("Disabled: not offered in pickers and not used by the AI Council.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("Key: ${vm.masked(p.id)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        val status = when {
                            p.lastTestAt == null -> "Not tested yet"
                            p.lastTestOk == true && p.lastTestVerified == true -> "Verified ${formatTime(p.lastTestAt)}"
                            p.lastTestOk == true -> "Reachable, key not verified (${formatTime(p.lastTestAt)})"
                            else -> "Last test failed (${formatTime(p.lastTestAt)})"
                        }
                        Text(status, style = MaterialTheme.typography.bodySmall, color = if (p.lastTestOk == false) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                        if (p.defaultModelId != null) Text("Default model: ${p.defaultModelId}", style = MaterialTheme.typography.bodySmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(onClick = { onModels(p.id) }) { Text("Models") }
                            if (!p.isDefault) TextButton(onClick = { vm.setDefault(p.id) }) { Text("Make default") }
                            TextButton(onClick = { deleting = p }) { Text("Remove", color = MaterialTheme.colorScheme.error) }
                        }
                    }
                }
            }
        }
    }
    deleting?.let { p -> ConfirmDialog("Remove ${p.name}?", "The provider and its stored API key are deleted from this device. Your chats stay.", "Remove", { vm.delete(p.id) }, { deleting = null }, destructive = true) }
}

// ---- add / edit -----------------------------------------------------------------------------------------------

data class ProviderForm(
    val presetKey: String = "custom_openai",
    val name: String = "",
    val baseUrl: String = "",
    val apiKey: String = "",
    val protocol: String = Protocols.OPENAI,
    val authHeader: String = "Authorization",
    val authScheme: String = "Bearer",
    val extraHeaders: String = "",
    val extraBody: String = "",
    val chatPath: String = "",
    val modelsPath: String = "",
    val maxTokensParam: String = "max_tokens",
    val streamUsage: Boolean = false,
    val keyCheckPath: String = "",
    val modelListNeedsAuth: Boolean = false,
    val nativeDocuments: Boolean = false,
    val defaultModel: String = "",
)

class ProviderEditVm(private val c: AppContainer, val providerId: String?) : ViewModel() {
    var form by mutableStateOf(ProviderForm())
    var loaded by mutableStateOf(providerId == null)
    var storedKeyMasked by mutableStateOf<String?>(null)
    var testing by mutableStateOf(false)
    var testResult by mutableStateOf<ConnectionTestResult?>(null)
    var error by mutableStateOf<String?>(null)
    var saving by mutableStateOf(false)
    private var createdAt = System.currentTimeMillis()
    private var wasDefault = false
    private var wasEnabled = true

    init {
        if (providerId != null) viewModelScope.launch {
            val e = c.providers.provider(providerId)
            if (e != null) {
                createdAt = e.createdAt; wasDefault = e.isDefault; wasEnabled = e.enabled
                form = ProviderForm(
                    e.presetKey, e.name, e.baseUrl, "", e.protocol, e.authHeader, e.authScheme,
                    e.extraHeadersJson?.let { Jx.parseObject(it) }?.entries?.joinToString("\n") { (k, v) -> "$k: ${(v as? JsonPrimitive)?.content ?: ""}" } ?: "",
                    e.extraBodyJson ?: "", e.chatPath ?: "", e.modelsPath ?: "", e.maxTokensParam, e.streamUsage, e.keyCheckPath ?: "", e.modelListNeedsAuth, e.nativeDocuments, e.defaultModelId ?: "",
                )
                storedKeyMasked = c.providers.maskedKey(providerId)
            }
            loaded = true
        }
    }

    fun preset(): ProviderPreset? = ProviderPresets.byKey(form.presetKey)

    fun applyPreset(p: ProviderPreset) {
        form = form.copy(
            presetKey = p.key, name = if (form.name.isBlank() || ProviderPresets.all.any { it.displayName == form.name }) p.displayName else form.name,
            baseUrl = p.baseUrl, protocol = p.protocol, authHeader = p.authHeader, authScheme = p.authScheme, maxTokensParam = p.maxTokensParam,
            streamUsage = p.streamUsage, keyCheckPath = p.keyCheckPath ?: "", modelListNeedsAuth = p.modelListNeedsAuth, nativeDocuments = p.nativeDocuments,
        )
        testResult = null
    }

    private fun parseHeaders(): Map<String, String>? {
        val out = LinkedHashMap<String, String>()
        for (line in form.extraHeaders.lines().filter { it.isNotBlank() }) {
            val i = line.indexOf(':'); if (i <= 0) return null
            out[line.substring(0, i).trim()] = line.substring(i + 1).trim()
        }
        return out
    }

    /** Validates the form and builds a config. Returns null and sets [error] when something is wrong. */
    private suspend fun buildConfig(): ProviderConfig? {
        val f = form
        if (f.name.isBlank()) { error = "Give the provider a name."; return null }
        val url = f.baseUrl.trim()
        if (!url.startsWith("https://")) { error = "The base URL must start with https:// (the app blocks plain http)."; return null }
        val headers = parseHeaders() ?: run { error = "Extra headers must be one per line, written Name: value."; return null }
        val body = if (f.extraBody.isBlank()) null else Jx.parseObject(f.extraBody) ?: run { error = "Extra request body must be a valid JSON object."; return null }
        val key = f.apiKey.trim().ifBlank { providerId?.let { c.providers.config(it)?.apiKey } ?: "" }
        error = null
        return ProviderConfig(
            id = providerId ?: "test", name = f.name.trim(), protocol = f.protocol, baseUrl = url, apiKey = key,
            authHeader = f.authHeader.trim(), authScheme = f.authScheme.trim(), extraHeaders = headers, extraBody = body,
            chatPath = f.chatPath.trim().ifBlank { null }, modelsPath = f.modelsPath.trim().ifBlank { null }, maxTokensParam = f.maxTokensParam.trim().ifBlank { "max_tokens" },
            streamUsage = f.streamUsage, keyCheckPath = f.keyCheckPath.trim().ifBlank { null }, modelListNeedsAuth = f.modelListNeedsAuth, nativeDocuments = f.nativeDocuments,
        )
    }

    fun test() {
        viewModelScope.launch {
            val cfg = buildConfig() ?: return@launch
            if (cfg.apiKey.isBlank() && preset()?.needsApiKey != false) { error = "Enter your API key first."; return@launch }
            testing = true; testResult = null
            testResult = c.providers.test(cfg, form.defaultModel.trim().ifBlank { null })
            testing = false
        }
    }

    fun save(onDone: (String) -> Unit) {
        viewModelScope.launch {
            val cfg = buildConfig() ?: return@launch
            saving = true
            val id = providerId ?: UUID.randomUUID().toString()
            val f = form
            val entity = ProviderEntity(
                id = id, presetKey = f.presetKey, name = cfg.name, protocol = cfg.protocol, baseUrl = cfg.baseUrl.trimEnd('/'), authHeader = cfg.authHeader, authScheme = cfg.authScheme,
                extraHeadersJson = if (cfg.extraHeaders.isEmpty()) null else Jx.from(cfg.extraHeaders).toString(), extraBodyJson = cfg.extraBody?.toString(),
                chatPath = cfg.chatPath, modelsPath = cfg.modelsPath, maxTokensParam = cfg.maxTokensParam, streamUsage = cfg.streamUsage, keyCheckPath = cfg.keyCheckPath,
                modelListNeedsAuth = cfg.modelListNeedsAuth, nativeDocuments = cfg.nativeDocuments, defaultModelId = f.defaultModel.trim().ifBlank { null },
                isDefault = wasDefault, enabled = wasEnabled, createdAt = createdAt,
            )
            c.providers.save(entity, f.apiKey.trim().ifBlank { null })
            testResult?.let { c.providers.saveTestResult(id, it) }
            f.defaultModel.trim().takeIf { it.isNotEmpty() }?.let { c.providers.addManualModel(id, it) }
            saving = false
            onDone(id)
        }
    }

    fun clearKey() { providerId?.let { c.providers.clearKey(it); storedKeyMasked = c.providers.maskedKey(it) } }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProviderEditScreen(providerId: String?, onBack: () -> Unit, onSaved: (String) -> Unit) {
    val vm = containerViewModel(key = "pe-$providerId") { ProviderEditVm(it, providerId) }
    val f = vm.form
    val ctx = LocalContext.current
    var showKey by remember { mutableStateOf(false) }
    var advanced by remember { mutableStateOf(providerId != null) }
    Scaffold(topBar = { AppTopBar(if (providerId == null) "Add provider" else "Edit provider", onBack) }) { pad ->
        Column(Modifier.padding(pad).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (providerId == null) {
                Text("Choose a provider", style = MaterialTheme.typography.titleMedium)
                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ProviderPresets.all.forEach { p -> FilterChip(selected = f.presetKey == p.key, onClick = { vm.applyPreset(p) }, label = { Text(p.displayName) }) }
                }
                vm.preset()?.let { p ->
                    Text(p.description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    p.keyHelpUrl?.let { url -> TextButton(onClick = { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }) { Text("Get an API key") } }
                }
            }
            OutlinedTextField(f.name, { vm.form = f.copy(name = it) }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(f.baseUrl, { vm.form = f.copy(baseUrl = it) }, label = { Text("Base URL") }, singleLine = true, modifier = Modifier.fillMaxWidth(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
            OutlinedTextField(
                f.apiKey, { vm.form = f.copy(apiKey = it) }, label = { Text(if (vm.storedKeyMasked != null) "API key (leave empty to keep ${vm.storedKeyMasked})" else "API key") },
                singleLine = true, modifier = Modifier.fillMaxWidth(), visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), trailingIcon = { TextButton(onClick = { showKey = !showKey }) { Text(if (showKey) "Hide" else "Show") } },
            )
            OutlinedTextField(f.defaultModel, { vm.form = f.copy(defaultModel = it) }, label = { Text("Default model ID (optional)") }, placeholder = { vm.preset()?.modelHint?.let { Text(it) } }, singleLine = true, modifier = Modifier.fillMaxWidth())
            InfoCard("Where your key is kept", "The key is encrypted with a key held by the Android Keystore and never leaves this device except in requests to this provider. It is never logged or shown in full. On a rooted or compromised device an attacker may still be able to read it while the app runs, so use a key with a spending limit.")

            TextButton(onClick = { advanced = !advanced }) { Text(if (advanced) "Hide advanced settings" else "Advanced settings (custom endpoint)") }
            if (advanced) {
                var menu by remember { mutableStateOf(false) }
                androidx.compose.foundation.layout.Box {
                    OutlinedButton(onClick = { menu = true }, modifier = Modifier.fillMaxWidth()) { Text("Protocol: ${Protocols.label(f.protocol)}") }
                    DropdownMenu(menu, { menu = false }) {
                        listOf(Protocols.OPENAI, Protocols.ANTHROPIC, Protocols.GEMINI).forEach { p -> DropdownMenuItem(text = { Text(Protocols.label(p)) }, onClick = { vm.form = f.copy(protocol = p); menu = false }) }
                    }
                }
                OutlinedTextField(f.authHeader, { vm.form = f.copy(authHeader = it) }, label = { Text("Auth header name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(f.authScheme, { vm.form = f.copy(authScheme = it) }, label = { Text("Auth scheme (e.g. Bearer; empty sends the raw key)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(f.extraHeaders, { vm.form = f.copy(extraHeaders = it) }, label = { Text("Extra headers (Name: value per line; stored unencrypted, no secrets)") }, modifier = Modifier.fillMaxWidth(), minLines = 2)
                OutlinedTextField(f.extraBody, { vm.form = f.copy(extraBody = it) }, label = { Text("Extra request body (JSON object, merged into every request)") }, modifier = Modifier.fillMaxWidth(), minLines = 2)
                OutlinedTextField(f.chatPath, { vm.form = f.copy(chatPath = it) }, label = { Text("Chat path override (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(f.modelsPath, { vm.form = f.copy(modelsPath = it) }, label = { Text("Models path override (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(f.maxTokensParam, { vm.form = f.copy(maxTokensParam = it) }, label = { Text("Max-tokens parameter name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                SwitchRow("Request token usage in streams", f.streamUsage) { vm.form = f.copy(streamUsage = it) }
                SwitchRow("Model list requires a valid key", f.modelListNeedsAuth) { vm.form = f.copy(modelListNeedsAuth = it) }
                SwitchRow("Provider accepts PDF files natively", f.nativeDocuments) { vm.form = f.copy(nativeDocuments = it) }
            }

            vm.error?.let { InfoCard("Check this", it, isError = true) }
            vm.testResult?.let { r ->
                InfoCard(if (r.ok) (if (r.authVerified) "Connected" else "Reachable, key not verified") else "Connection failed", r.summary() + (r.latencyMs?.let { "\nLatency: $it ms" } ?: ""), isError = !r.ok) {
                    r.steps.forEach { s ->
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(if (s.ok) Icons.Filled.CheckCircle else Icons.Filled.Error, null, tint = if (s.ok) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.error, modifier = Modifier.height(18.dp))
                            Text("${s.label}: ${s.detail}", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    r.error?.let { Text(it.advice, style = MaterialTheme.typography.bodySmall) }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(onClick = { vm.test() }, enabled = !vm.testing, modifier = Modifier.weight(1f)) { Text(if (vm.testing) "Testing..." else "Test connection") }
                Button(onClick = { vm.save(onSaved) }, enabled = !vm.saving && vm.loaded, modifier = Modifier.weight(1f)) { Text("Save") }
            }
            if (providerId != null && vm.storedKeyMasked != null && vm.storedKeyMasked != "Not set") TextButton(onClick = { vm.clearKey() }) { Text("Delete stored key", color = MaterialTheme.colorScheme.error) }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Switch(checked, onChange)
    }
}

// ---- model list ------------------------------------------------------------------------------------------------

class ModelsVm(private val c: AppContainer, val providerId: String) : ViewModel() {
    val provider: StateFlow<ProviderEntity?> = c.providers.observeProviders().map { l -> l.firstOrNull { it.id == providerId } }.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val models: StateFlow<List<ModelEntity>> = c.providers.observeModels(providerId).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    var refreshing by mutableStateOf(false)
    var message by mutableStateOf<String?>(null)
    var error by mutableStateOf<String?>(null)

    fun refresh() = viewModelScope.launch {
        refreshing = true; error = null; message = null
        try { val n = c.providers.refreshModels(providerId); message = "$n models loaded from the provider." }
        catch (e: app.omniagent.core.provider.ProviderException) { error = e.userMessage + " " + e.advice }
        catch (e: Exception) { error = e.message ?: "Could not load models" }
        refreshing = false
    }
    fun favorite(m: ModelEntity) = viewModelScope.launch { c.providers.setFavorite(providerId, m.modelId, !m.favorite) }
    fun setDefault(m: ModelEntity) = viewModelScope.launch { c.providers.setDefaultModel(providerId, m.modelId) }
    fun addManual(id: String) = viewModelScope.launch { c.providers.addManualModel(providerId, id) }
}

fun contextLabel(n: Int?): String = when { n == null -> "Context unknown"; n >= 1_000_000 -> "${n / 1_000_000}M context"; n >= 1000 -> "${n / 1000}K context"; else -> "$n context" }

@Composable
fun ModelRow(m: ModelEntity, selected: Boolean, onClick: () -> Unit, onFavorite: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(m.displayName, style = MaterialTheme.typography.titleMedium, color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
            if (m.displayName != m.modelId) Text(m.modelId, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Chip(contextLabel(m.contextWindow))
                Chip("Tools: " + labelTri(m.tools)); Chip("Vision: " + labelTri(m.vision)); Chip("Streaming: " + labelTri(m.streaming))
                if (m.promptPricePerMTok != null) Chip("$${trimNum(m.promptPricePerMTok)} in / $${trimNum(m.completionPricePerMTok ?: 0.0)} out per 1M")
                if (m.manuallyAdded) Chip("Added by you")
            }
        }
        IconButton(onClick = onFavorite) { Icon(if (m.favorite) Icons.Filled.Star else Icons.Filled.StarBorder, "Favorite", tint = if (m.favorite) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

private fun labelTri(t: String) = when (t.toTri()) { Tri.YES -> "yes"; Tri.NO -> "no"; Tri.UNKNOWN -> "unknown" }
private fun trimNum(d: Double) = if (d >= 1) String.format(java.util.Locale.US, "%.2f", d) else String.format(java.util.Locale.US, "%.3f", d)

@Composable
fun ProviderModelsScreen(providerId: String, onBack: () -> Unit) {
    val vm = containerViewModel(key = "models-$providerId") { ModelsVm(it, providerId) }
    val models by vm.models.collectAsState()
    val provider by vm.provider.collectAsState()
    var query by remember { mutableStateOf("") }
    var chatOnly by remember { mutableStateOf(true) }
    var adding by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { if (vm.models.value.isEmpty()) vm.refresh() }
    val shown = models.filter { (!chatOnly || it.isChat) && (query.isBlank() || it.modelId.contains(query, true) || it.displayName.contains(query, true)) }
    Scaffold(topBar = { AppTopBar(provider?.name ?: "Models", onBack) { IconButton(onClick = { vm.refresh() }, enabled = !vm.refreshing) { Icon(Icons.Filled.Refresh, "Refresh models") } } }) { pad ->
        Column(Modifier.padding(pad)) {
            OutlinedTextField(query, { query = it }, label = { Text("Search models") }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp))
            Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Checkbox(chatOnly, { chatOnly = it }); Text("Hide embedding/audio models", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                TextButton(onClick = { adding = true }) { Text("Add by ID") }
            }
            if (vm.refreshing) androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth())
            vm.error?.let { InfoCard("Could not load the model list", it, Modifier.padding(16.dp), isError = true) }
            vm.message?.let { Text(it, Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary) }
            LazyColumn(Modifier.fillMaxSize()) {
                items(shown, key = { it.modelId }) { m -> ModelRow(m, m.modelId == provider?.defaultModelId, onClick = { vm.setDefault(m) }, onFavorite = { vm.favorite(m) }); HorizontalDivider() }
                if (shown.isEmpty() && !vm.refreshing) item { Text("No models to show. Capabilities are only shown when the provider reports them; otherwise they say unknown.", Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium) }
            }
        }
    }
    if (adding) app.omniagent.ai.ui.components.TextInputDialog("Add model ID", label = "Model ID", onConfirm = { vm.addManual(it) }, onDismiss = { adding = false })
}

// ---- picker used in chat ----------------------------------------------------------------------------------------

class PickerVm(private val c: AppContainer, initialProviderId: String?) : ViewModel() {
    val providers: StateFlow<List<ProviderEntity>> = c.providers.observeProviders().map { l -> l.filter { it.enabled } }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    var providerId by mutableStateOf(initialProviderId)
    val recents: StateFlow<List<ModelEntity>> = c.providers.observeRecents().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    var refreshing by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)

    fun modelsFlow(pid: String) = c.providers.observeModels(pid)
    fun refresh(pid: String) = viewModelScope.launch {
        refreshing = true; error = null
        try { c.providers.refreshModels(pid) } catch (e: app.omniagent.core.provider.ProviderException) { error = e.userMessage } catch (e: Exception) { error = e.message }
        refreshing = false
    }
    fun favorite(m: ModelEntity) = viewModelScope.launch { c.providers.setFavorite(m.providerId, m.modelId, !m.favorite) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelPickerSheet(currentProviderId: String?, currentModelId: String?, onPick: (providerId: String, modelId: String) -> Unit, onManageProviders: () -> Unit, onDismiss: () -> Unit) {
    val vm = containerViewModel(key = "picker") { PickerVm(it, currentProviderId) }
    val providers by vm.providers.collectAsState()
    val recents by vm.recents.collectAsState()
    val pid = vm.providerId ?: providers.firstOrNull { it.isDefault }?.id ?: providers.firstOrNull()?.id
    var query by remember { mutableStateOf("") }
    val models by (if (pid != null) vm.modelsFlow(pid) else kotlinx.coroutines.flow.flowOf(emptyList())).collectAsState(initial = emptyList())
    LaunchedEffect(pid) { if (pid != null && models.isEmpty()) vm.refresh(pid) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
            Text("Choose a model", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 16.dp))
            if (providers.isEmpty()) {
                EmptyState(Icons.Filled.Cloud, "No provider yet", "Add a provider and API key first.") { Button(onClick = { onDismiss(); onManageProviders() }) { Text("Add provider") } }
                return@Column
            }
            androidx.compose.foundation.layout.FlowRow(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                providers.forEach { p -> FilterChip(selected = p.id == pid, onClick = { vm.providerId = p.id }, label = { Text(p.name) }) }
            }
            OutlinedTextField(query, { query = it }, label = { Text("Search") }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp))
            val filtered = models.filter { it.isChat && (query.isBlank() || it.modelId.contains(query, true) || it.displayName.contains(query, true)) }
            val recentIds = recents.filter { it.providerId == pid }.map { it.modelId }.toSet()
            val ordered = filtered.sortedWith(compareByDescending<ModelEntity> { it.favorite }.thenByDescending { it.modelId in recentIds })
            if (vm.refreshing) androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
            vm.error?.let { Text(it, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            Row(Modifier.padding(horizontal = 8.dp)) {
                TextButton(onClick = { pid?.let { vm.refresh(it) } }) { Text("Refresh list") }
                TextButton(onClick = { onDismiss(); onManageProviders() }) { Text("Manage providers") }
            }
            LazyColumn(Modifier.height(380.dp)) {
                items(ordered, key = { it.modelId }) { m ->
                    ModelRow(m, selected = m.providerId == currentProviderId && m.modelId == currentModelId, onClick = { onPick(m.providerId, m.modelId); onDismiss() }, onFavorite = { vm.favorite(m) })
                }
                if (ordered.isEmpty() && !vm.refreshing) item { Text("No models listed. Open Manage providers > Models to add a model ID by hand.", Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium) }
            }
        }
    }
}
