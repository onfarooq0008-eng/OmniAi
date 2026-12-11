@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.omniagent.ai.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.omniagent.ai.AppContainer
import app.omniagent.ai.data.CouncilJson
import app.omniagent.ai.data.db.AIGroupEntity
import app.omniagent.ai.data.db.AIGroupMemberEntity
import app.omniagent.ai.data.db.GroupTaskEntity
import app.omniagent.ai.data.db.ProjectEntity
import app.omniagent.ai.data.repo.CouncilTemplate
import app.omniagent.ai.data.repo.CouncilTemplates
import app.omniagent.ai.data.repo.MemberView
import app.omniagent.ai.data.triLabel
import app.omniagent.ai.ui.components.AppTopBar
import app.omniagent.ai.ui.components.Chip
import app.omniagent.ai.ui.components.ConfirmDialog
import app.omniagent.ai.ui.components.InfoCard
import app.omniagent.ai.ui.components.SectionTitle
import app.omniagent.ai.ui.components.TextInputDialog
import app.omniagent.ai.ui.containerViewModel
import app.omniagent.ai.ui.formatTime
import app.omniagent.core.council.CouncilConfig
import app.omniagent.core.council.CouncilMode
import app.omniagent.core.council.CouncilPreflight
import app.omniagent.core.council.CouncilRole
import app.omniagent.core.council.CustomStage
import app.omniagent.core.council.Roles
import app.omniagent.core.council.StageKind
import kotlinx.coroutines.launch
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items

// ---- AI Council home --------------------------------------------------------------------------------------------------

class CouncilHomeVm(val c: AppContainer) : ViewModel() {
    val groups = c.council.observeGroups()
    val templates = c.council.observeTemplates()
    val tasks = c.db.council().observeRecentTasks(15)
    fun fromTemplate(t: CouncilTemplate, onDone: (String) -> Unit) = viewModelScope.launch { onDone(c.council.createFromTemplate(t)) }
    fun fromSaved(id: String, onDone: (String) -> Unit) = viewModelScope.launch { c.council.createFromSavedTemplate(id)?.let(onDone) }
    fun delete(id: String) = viewModelScope.launch { c.council.deleteGroup(id) }
}

@Composable
fun CouncilHomeScreen(onBack: () -> Unit, onOpenGroup: (String) -> Unit, onOpenTask: (String) -> Unit) {
    val vm = containerViewModel { CouncilHomeVm(it) }
    val groups by vm.groups.collectAsState(initial = emptyList())
    val saved by vm.templates.collectAsState(initial = emptyList())
    val tasks by vm.tasks.collectAsState(initial = emptyList())
    var deleting by remember { mutableStateOf<AIGroupEntity?>(null) }
    Scaffold(topBar = { AppTopBar("AI Council", onBack) }) { pad ->
        LazyColumn(Modifier.padding(pad), contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item { Text("Multiple AI models. One shared workspace. One collaborative mission.", style = MaterialTheme.typography.titleMedium) }
            item { InfoCard("Real calls, real cost", "Every member is a real request to its own account. A round calls each model once, so costs add up. Set a token or cost cap in the group and watch Usage. Members only see what the orchestrator sends them, never your keys.") }
            item { SectionTitle("Your groups") }
            if (groups.isEmpty()) item { Text("No group yet. Pick a template below or create an empty group.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            items(groups, key = { it.id }) { g ->
                Card(Modifier.fillMaxWidth().clickable { onOpenGroup(g.id) }, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(g.icon, style = MaterialTheme.typography.headlineMedium, modifier = Modifier.padding(end = 12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(g.name, style = MaterialTheme.typography.titleMedium)
                            Text(runCatching { CouncilMode.valueOf(g.mode).label }.getOrDefault(g.mode) + " · updated " + formatTime(g.updatedAt), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (g.description.isNotBlank()) Text(g.description, style = MaterialTheme.typography.bodySmall, maxLines = 2)
                        }
                        TextButton(onClick = { deleting = g }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
                    }
                }
            }
            item { SectionTitle("Start from a template") }
            items(CouncilTemplates.all, key = { it.id }) { t ->
                Card(Modifier.fillMaxWidth().clickable { vm.fromTemplate(t, onOpenGroup) }, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
                    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(t.icon, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(end = 12.dp))
                        Column { Text(t.name, style = MaterialTheme.typography.titleSmall); Text(t.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                }
            }
            if (saved.isNotEmpty()) {
                item { SectionTitle("Your saved templates") }
                items(saved, key = { it.id }) { t ->
                    Card(Modifier.fillMaxWidth().clickable { vm.fromSaved(t.id, onOpenGroup) }, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
                        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(t.icon, modifier = Modifier.padding(end = 12.dp)); Column(Modifier.weight(1f)) { Text(t.name); Text("Saved template with its models and roles", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                            TextButton(onClick = { vm.delete(t.id) }) { Text("Remove") }
                        }
                    }
                }
            }
            if (tasks.isNotEmpty()) {
                item { SectionTitle("Recent discussions") }
                items(tasks, key = { it.id }) { t -> TaskRow(t, onOpenTask) }
            }
        }
    }
    deleting?.let { g -> ConfirmDialog("Delete group?", "\"${g.name}\" and its discussion history will be removed.", "Delete", { vm.delete(g.id); deleting = null }, { deleting = null }, destructive = true) }
}

@Composable
private fun TaskRow(t: GroupTaskEntity, onOpen: (String) -> Unit) {
    Card(Modifier.fillMaxWidth().clickable { onOpen(t.id) }, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.padding(12.dp)) {
            Text(t.prompt.take(120), style = MaterialTheme.typography.bodyMedium, maxLines = 2)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) { Chip(t.status.lowercase().replace('_', ' ')); Text(formatTime(t.startedAt), style = MaterialTheme.typography.bodySmall) }
        }
    }
}

// ---- Group editor ------------------------------------------------------------------------------------------------------

class GroupEditorVm(val c: AppContainer, val groupId: String) : ViewModel() {
    var group by mutableStateOf<AIGroupEntity?>(null)
    var cfg by mutableStateOf(CouncilConfig())
    val members = c.council.observeMemberViews(groupId)
    val roles = c.council.observeRoles()
    val projects = c.projects.observeProjects()
    val availability = mutableStateMapOf<String, String>()
    var checking by mutableStateOf(false)
    var message by mutableStateOf<String?>(null)
    val warnings = mutableStateListOf<String>()
    var worstCase by mutableStateOf(0)

    init {
        viewModelScope.launch {
            val g = c.council.group(groupId) ?: return@launch
            val ms = c.council.members(groupId)
            group = g
            cfg = CouncilJson.decode(g.configJson, g.mode, g.instructions, ms.firstOrNull { it.isLead }?.id, ms.firstOrNull { it.isModerator }?.id)
            refreshPreflight()
        }
    }

    fun refreshPreflight() = viewModelScope.launch {
        val pf = CouncilPreflight.check(c.council.participants(groupId), cfg)
        warnings.clear(); warnings.addAll(pf.errors.map { "Cannot start: $it" } + pf.warnings); worstCase = pf.worstCaseCalls
    }

    fun edit(f: (AIGroupEntity) -> AIGroupEntity) { val g = group ?: return; val n = f(g); group = n; viewModelScope.launch { c.council.saveGroupOnly(n.copy(configJson = CouncilJson.encode(cfg))) } }
    fun editCfg(f: (CouncilConfig) -> CouncilConfig) { cfg = f(cfg); val g = group ?: return; viewModelScope.launch { c.council.saveGroupOnly(g.copy(configJson = CouncilJson.encode(cfg), instructions = cfg.groupInstructions)); refreshPreflight() } }
    fun setMode(m: CouncilMode) { editCfg { it.copy(mode = m) }; edit { it.copy(mode = m.name) } }

    fun saveMember(m: AIGroupMemberEntity) = viewModelScope.launch { c.council.saveMember(m); refreshPreflight() }
    fun removeMember(id: String) = viewModelScope.launch { c.council.removeMember(id); refreshPreflight() }
    fun setLead(m: AIGroupMemberEntity, all: List<AIGroupMemberEntity>) = viewModelScope.launch { all.forEach { c.council.saveMember(it.copy(isLead = it.id == m.id && !m.isLead)) }; refreshPreflight() }
    fun setModerator(m: AIGroupMemberEntity, all: List<AIGroupMemberEntity>) = viewModelScope.launch { all.forEach { c.council.saveMember(it.copy(isModerator = it.id == m.id && !m.isModerator)) }; refreshPreflight() }
    fun addMember(providerId: String, modelId: String, position: Int) = viewModelScope.launch {
        c.council.saveMember(AIGroupMemberEntity(java.util.UUID.randomUUID().toString(), groupId, providerId, modelId, "generalist", position)); refreshPreflight()
    }

    fun check() = viewModelScope.launch {
        checking = true; message = null
        try { availability.clear(); availability.putAll(c.council.checkAvailability(groupId)) } catch (e: Exception) { message = e.message ?: "Check failed" }
        checking = false; refreshPreflight()
    }

    fun saveRole(r: CouncilRole) = viewModelScope.launch { c.council.saveRole(r) }
    fun saveTemplate(name: String) = viewModelScope.launch { c.council.saveAsTemplate(groupId, name); message = "Saved as a template. Find it on the AI Council home screen." }
    suspend fun start(task: String, projectId: String?): String = c.councilRunner.start(groupId, task, projectId)
}

@Composable
fun GroupEditorScreen(groupId: String, onBack: () -> Unit, onOpenTask: (String) -> Unit, onOpenProviders: () -> Unit) {
    val vm = containerViewModel(key = "group-$groupId") { GroupEditorVm(it, groupId) }
    val g = vm.group
    val members by vm.members.collectAsState(initial = emptyList())
    val customRoles by vm.roles.collectAsState(initial = emptyList())
    val projects by vm.projects.collectAsState(initial = emptyList())
    var picker by remember { mutableStateOf(false) }
    var runDialog by remember { mutableStateOf(false) }
    var newRole by remember { mutableStateOf(false) }
    var saveTpl by remember { mutableStateOf(false) }
    var stageDialog by remember { mutableStateOf(false) }
    val allRoles = Roles.all + customRoles.map { CouncilRole(it.id, it.name, it.instructions, it.canWriteFiles, builtin = false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()

    Scaffold(topBar = { AppTopBar(g?.name ?: "Group", onBack) }) { pad ->
        if (g == null) return@Scaffold
        Column(Modifier.padding(pad).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            vm.message?.let { InfoCard("Note", it) }
            OutlinedTextField(g.name, { v -> vm.edit { it.copy(name = v) } }, label = { Text("Group name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(g.description, { v -> vm.edit { it.copy(description = v) } }, label = { Text("Description") }, modifier = Modifier.fillMaxWidth(), maxLines = 3)
            Text("Icon", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("🧠", "🤖", "🌐", "🔎", "📈", "💻", "✨", "🛡️", "🎨").forEach { e -> FilterChip(selected = g.icon == e, onClick = { vm.edit { it.copy(icon = e) } }, label = { Text(e) }) }
            }

            SectionTitle("Collaboration mode")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) { CouncilMode.entries.forEach { m -> FilterChip(selected = vm.cfg.mode == m, onClick = { vm.setMode(m) }, label = { Text(m.label) }) } }
            Text(vm.cfg.mode.blurb, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (vm.cfg.mode == CouncilMode.CUSTOM) {
                vm.cfg.customStages.forEachIndexed { i, s ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("${i + 1}. ${s.name} (${s.kind.name.lowercase()})", Modifier.weight(1f)); TextButton(onClick = { vm.editCfg { c -> c.copy(customStages = c.customStages.filterIndexed { j, _ -> j != i }) } }) { Text("Remove") }
                    }
                }
                OutlinedButton(onClick = { stageDialog = true }) { Text("Add stage") }
            }

            SectionTitle("Models (${members.size})")
            Text("Each card is one account and model. Add the same provider several times with different keys or models.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            members.forEach { mv -> MemberCard(mv, allRoles, vm.availability[mv.member.id], members.map { it.member },
                onChange = { vm.saveMember(it) }, onRemove = { vm.removeMember(mv.member.id) }, onLead = { vm.setLead(mv.member, members.map { it.member }) }, onModerator = { vm.setModerator(mv.member, members.map { it.member }) }, onChooseModel = { picker = true; pickingFor = mv.member.id }, onNewRole = { newRole = true }) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { pickingFor = null; picker = true }) { Text("Add model") }
                OutlinedButton(onClick = { vm.check() }, enabled = !vm.checking && members.isNotEmpty()) { Text(if (vm.checking) "Checking…" else "Check availability") }
            }

            SectionTitle("Limits")
            LimitsEditor(vm)

            SectionTitle("Shared tools")
            SwitchLine("Web search through the orchestrator", vm.cfg.allowSearch) { v -> vm.editCfg { it.copy(allowSearch = v) } }
            SwitchLine("Let writer roles create and edit project files", vm.cfg.allowFileWrites) { v -> vm.editCfg { it.copy(allowFileWrites = v) } }
            SwitchLine("Finish early when nothing is left to discuss", vm.cfg.earlyFinish) { v -> vm.editCfg { it.copy(earlyFinish = v) } }
            Text("Project the group works in", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(selected = g.projectId == null, onClick = { vm.edit { it.copy(projectId = null) } }, label = { Text("None") })
                projects.forEach { p -> FilterChip(selected = g.projectId == p.id, onClick = { vm.edit { it.copy(projectId = p.id) } }, label = { Text(p.name) }) }
            }
            OutlinedTextField(vm.cfg.groupInstructions, { v -> vm.editCfg { it.copy(groupInstructions = v) } }, label = { Text("Group instructions (sent to every member)") }, minLines = 2, maxLines = 6, modifier = Modifier.fillMaxWidth())

            if (vm.warnings.isNotEmpty()) InfoCard("Before you start", vm.warnings.joinToString("\n• ", prefix = "• ") + "\n• Worst case: ${vm.worstCase} model calls.")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { runDialog = true }, enabled = members.any { it.member.enabled && it.member.providerId.isNotBlank() }) { Text("Enter task and start") }
                OutlinedButton(onClick = { saveTpl = true }) { Text("Save as template") }
            }
            TextButton(onClick = onOpenProviders) { Text("Manage accounts and API keys") }
            Spacer(Modifier.height(24.dp))
        }
    }
    if (picker) ModelPickerSheet(currentProviderId = null, currentModelId = null, onPick = { pid, mid ->
        val target = pickingFor
        if (target == null) vm.addMember(pid, mid, members.size)
        else members.firstOrNull { it.member.id == target }?.let { vm.saveMember(it.member.copy(providerId = pid, modelId = mid)) }
    }, onManageProviders = onOpenProviders, onDismiss = { picker = false })
    if (newRole) RoleDialog({ newRole = false }) { vm.saveRole(it); newRole = false }
    if (saveTpl) TextInputDialog("Save as template", g?.name.orEmpty(), "Template name", "Save", onConfirm = { vm.saveTemplate(it); saveTpl = false }, onDismiss = { saveTpl = false })
    if (stageDialog) StageDialog(allRoles, { stageDialog = false }) { s -> vm.editCfg { it.copy(customStages = it.customStages + s) }; stageDialog = false }
    if (runDialog) RunDialog(vm, projects, g?.projectId, { runDialog = false }) { task, pid -> runDialog = false; scope.launch { onOpenTask(vm.start(task, pid)) } }
}

private var pickingFor: String? = null

@Composable
private fun SwitchLine(label: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) { Text(label, Modifier.weight(1f)); Switch(value, onChange) }
}

@Composable
private fun LimitsEditor(vm: GroupEditorVm) {
    val c = vm.cfg
    Text("Maximum rounds: ${c.maxRounds} (the last round is always the final positions)")
    Slider(c.maxRounds.toFloat(), { v -> vm.editCfg { it.copy(maxRounds = v.toInt()) } }, valueRange = 1f..10f, steps = 8)
    Text("Models answering at the same time: ${c.maxParallel}")
    Slider(c.maxParallel.toFloat(), { v -> vm.editCfg { it.copy(maxParallel = v.toInt()) } }, valueRange = 1f..8f, steps = 6)
    Text("Maximum tool calls (searches + file operations): ${c.maxToolCalls}")
    Slider(c.maxToolCalls.toFloat(), { v -> vm.editCfg { it.copy(maxToolCalls = v.toInt()) } }, valueRange = 0f..100f)
    Text("Maximum task duration: ${c.maxDurationMs / 60_000} min")
    Slider((c.maxDurationMs / 60_000).toFloat(), { v -> vm.editCfg { it.copy(maxDurationMs = v.toLong() * 60_000) } }, valueRange = 2f..120f)
    Text("Timeout per model call: ${c.perCallTimeoutMs / 1000}s, retries: ${c.maxRetries}")
    Slider((c.perCallTimeoutMs / 1000).toFloat(), { v -> vm.editCfg { it.copy(perCallTimeoutMs = v.toLong() * 1000) } }, valueRange = 20f..300f)
    var tokens by remember(c.maxTotalTokens) { mutableStateOf(c.maxTotalTokens?.toString().orEmpty()) }
    var cost by remember(c.maxCostUsd) { mutableStateOf(c.maxCostUsd?.toString().orEmpty()) }
    OutlinedTextField(tokens, { v -> tokens = v.filter { it.isDigit() }; vm.editCfg { it.copy(maxTotalTokens = tokens.toIntOrNull()) } }, label = { Text("Maximum tokens for the whole task (empty = no cap)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    OutlinedTextField(cost, { v -> cost = v.filter { it.isDigit() || it == '.' }; vm.editCfg { it.copy(maxCostUsd = cost.toDoubleOrNull()) } }, label = { Text("Maximum cost in USD (empty = no cap)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    Text("A cost cap is only enforced for calls whose cost the provider reports (OpenRouter) or that you gave a price for. Caps are checked between calls, so a call already running can slightly exceed them.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun MemberCard(
    mv: MemberView, roles: List<CouncilRole>, availability: String?, all: List<AIGroupMemberEntity>,
    onChange: (AIGroupMemberEntity) -> Unit, onRemove: () -> Unit, onLead: () -> Unit, onModerator: () -> Unit, onChooseModel: () -> Unit, onNewRole: () -> Unit,
) {
    val m = mv.member
    var roleMenu by remember { mutableStateOf(false) }
    var priceDialog by remember { mutableStateOf(false) }
    Card(colors = CardDefaults.cardColors(containerColor = if (m.enabled) MaterialTheme.colorScheme.surfaceContainer else MaterialTheme.colorScheme.surfaceContainerLowest)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(if (m.providerId.isBlank()) "Choose a model for this role" else mv.modelName, style = MaterialTheme.typography.titleSmall)
                    Text("Account: ${mv.providerName}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(m.enabled, { onChange(m.copy(enabled = it)) })
            }
            Text(availability ?: mv.connection, style = MaterialTheme.typography.bodySmall, color = if (mv.connectionOk == false) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
            Text("Context: ${mv.contextWindow?.let { "${it / 1000}k tokens" } ?: "unknown"} · Tools: ${triLabel(mv.tools)} · Vision: ${triLabel(mv.vision)}", style = MaterialTheme.typography.bodySmall)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box1 { OutlinedButton(onClick = { roleMenu = true }) { Text("Role: ${mv.roleName}") }
                    DropdownMenu(roleMenu, { roleMenu = false }) {
                        roles.forEach { r -> DropdownMenuItem(text = { Text(r.name) }, onClick = { onChange(m.copy(roleId = r.id)); roleMenu = false }) }
                        HorizontalDivider(); DropdownMenuItem(text = { Text("New custom role…") }, onClick = { roleMenu = false; onNewRole() })
                    } }
                TextButton(onClick = onChooseModel) { Text(if (m.providerId.isBlank()) "Choose" else "Change") }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(selected = m.isLead, onClick = onLead, label = { Text("Lead") })
                FilterChip(selected = m.isModerator, onClick = onModerator, label = { Text("Moderator") })
                AssistChip2("Price", if (m.priceInPerM != null) "$${m.priceInPerM}/$${m.priceOutPerM} per M" else "not set") { priceDialog = true }
                TextButton(onClick = onRemove) { Text("Remove", color = MaterialTheme.colorScheme.error) }
            }
        }
    }
    if (priceDialog) PriceDialog(m, { priceDialog = false }) { a, b -> onChange(m.copy(priceInPerM = a, priceOutPerM = b)); priceDialog = false }
}

@Composable private fun Box1(content: @Composable () -> Unit) = androidx.compose.foundation.layout.Box { content() }

@Composable
private fun AssistChip2(label: String, value: String, onClick: () -> Unit) {
    androidx.compose.material3.AssistChip(onClick = onClick, label = { Text("$label: $value") })
}

@Composable
private fun PriceDialog(m: AIGroupMemberEntity, onDismiss: () -> Unit, onSave: (Double?, Double?) -> Unit) {
    var a by remember { mutableStateOf(m.priceInPerM?.toString().orEmpty()) }; var b by remember { mutableStateOf(m.priceOutPerM?.toString().orEmpty()) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Price per million tokens (USD)") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Optional. Only used to estimate cost when the provider reports none. Leave empty if you do not know it; nothing is guessed.", style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(a, { a = it.filter { c -> c.isDigit() || c == '.' } }, label = { Text("Input") }, singleLine = true)
            OutlinedTextField(b, { b = it.filter { c -> c.isDigit() || c == '.' } }, label = { Text("Output") }, singleLine = true) } },
        confirmButton = { TextButton(onClick = { val x = a.toDoubleOrNull(); val y = b.toDoubleOrNull(); if (x != null && y != null) onSave(x, y) else onSave(null, null) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

@Composable
private fun RoleDialog(onDismiss: () -> Unit, onSave: (CouncilRole) -> Unit) {
    var name by remember { mutableStateOf("") }; var ins by remember { mutableStateOf("") }; var write by remember { mutableStateOf(false) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("New custom role") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(name, { name = it }, label = { Text("Role name") }, singleLine = true)
            OutlinedTextField(ins, { ins = it }, label = { Text("System instructions for this role") }, minLines = 3)
            SwitchLine("May create and edit project files", write) { write = it } } },
        confirmButton = { TextButton(onClick = { if (name.isNotBlank() && ins.isNotBlank()) onSave(Roles.custom(name, ins, write)) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

@Composable
private fun StageDialog(roles: List<CouncilRole>, onDismiss: () -> Unit, onSave: (CustomStage) -> Unit) {
    var name by remember { mutableStateOf("") }; var kind by remember { mutableStateOf(StageKind.PROPOSE) }; var ins by remember { mutableStateOf("") }
    val selected = remember { mutableStateListOf<String>() }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Add stage") },
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(name, { name = it }, label = { Text("Stage name") }, singleLine = true)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) { StageKind.entries.filter { it != StageKind.RESEARCH }.forEach { k -> FilterChip(selected = kind == k, onClick = { kind = k }, label = { Text(k.name.lowercase()) }) } }
            OutlinedTextField(ins, { ins = it }, label = { Text("Instruction (optional)") }, minLines = 2)
            Text("Only these roles take part (none selected = everyone)", style = MaterialTheme.typography.bodySmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) { roles.forEach { r -> FilterChip(selected = r.id in selected, onClick = { if (r.id in selected) selected.remove(r.id) else selected.add(r.id) }, label = { Text(r.name) }) } }
        } },
        confirmButton = { TextButton(onClick = { onSave(CustomStage(name.ifBlank { kind.name.lowercase() }, kind, selected.toSet(), ins)) }) { Text("Add") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

@Composable
private fun RunDialog(vm: GroupEditorVm, projects: List<ProjectEntity>, defaultProject: String?, onDismiss: () -> Unit, onStart: (String, String?) -> Unit) {
    var task by remember { mutableStateOf("") }
    var project by remember { mutableStateOf(defaultProject) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Group task") },
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(task, { task = it }, label = { Text("What should the council do?") }, minLines = 4, modifier = Modifier.fillMaxWidth())
            Text("Project (shared workspace)", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                FilterChip(selected = project == null, onClick = { project = null }, label = { Text("None") })
                projects.forEach { p -> FilterChip(selected = project == p.id, onClick = { project = p.id }, label = { Text(p.name) }) }
            }
            if (vm.warnings.isNotEmpty()) Text("Heads-up:\n• " + vm.warnings.joinToString("\n• ") + "\n• Worst case ${vm.worstCase} model calls.", style = MaterialTheme.typography.bodySmall)
        } },
        confirmButton = { TextButton(onClick = { if (task.isNotBlank()) onStart(task.trim(), project) }, enabled = task.isNotBlank()) { Text("Start") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}
