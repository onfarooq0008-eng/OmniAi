@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.omniagent.ai.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.omniagent.ai.AppContainer
import app.omniagent.ai.agent.RunUiState
import app.omniagent.ai.data.Attachment
import app.omniagent.ai.data.attachments
import app.omniagent.ai.data.db.ConversationEntity
import app.omniagent.ai.data.db.MessageEntity
import app.omniagent.ai.data.toToolCalls
import app.omniagent.ai.ui.components.Chip
import app.omniagent.ai.ui.components.ConfirmDialog
import app.omniagent.ai.ui.components.InfoCard
import app.omniagent.ai.ui.components.MarkdownView
import app.omniagent.ai.ui.components.TextInputDialog
import app.omniagent.ai.ui.containerViewModel
import app.omniagent.ai.ui.formatBytes
import app.omniagent.core.agent.ApprovalDecision
import app.omniagent.core.agent.PlanStatus
import app.omniagent.core.agent.ToolRisk
import app.omniagent.core.json.Jx
import app.omniagent.core.provider.ToolCall
import app.omniagent.core.workspace.ProjectKind
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class ChatVm(private val c: AppContainer, val id: String) : ViewModel() {
    val conversation: StateFlow<ConversationEntity?> = c.chats.observeConversation(id).stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val messages: StateFlow<List<MessageEntity>> = c.chats.observeMessages(id).stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val run: StateFlow<RunUiState?> = c.runner.states.map { it[id] }.stateIn(viewModelScope, SharingStarted.Eagerly, c.runner.states.value[id])
    val projectName: StateFlow<String?> = combine(conversation, c.projects.observeProjects()) { conv, ps -> ps.firstOrNull { it.id == conv?.projectId }?.name }.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    /** "Provider / model" currently in effect (conversation choice, else provider default). */
    val modelLabel: StateFlow<String?> = combine(conversation, c.providers.observeProviders()) { conv, provs ->
        val p = provs.firstOrNull { it.id == conv?.providerId } ?: provs.firstOrNull { it.isDefault } ?: provs.firstOrNull()
        val m = conv?.modelId ?: p?.defaultModelId
        if (p == null) null else if (m == null) "${p.name}: choose a model" else m
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    var input by mutableStateOf("")
    val attachments = mutableStateListOf<Attachment>()
    var attaching by mutableStateOf(false)
    var snack by mutableStateOf<String?>(null)

    init { viewModelScope.launch { input = c.chats.conversation(id)?.draft.orEmpty() } }

    fun saveDraft() = viewModelScope.launch { c.chats.saveDraft(id, input) }

    fun send() {
        val text = input.trim()
        if ((text.isEmpty() && attachments.isEmpty()) || c.runner.isRunning(id)) return
        val atts = attachments.toList()
        input = ""; attachments.clear()
        viewModelScope.launch { c.chats.saveDraft(id, ""); c.chats.addUserMessage(id, text, atts); c.runner.start(id) }
    }

    fun stop() = c.runner.cancel(id)

    fun regenerate() = viewModelScope.launch {
        val last = messages.value.lastOrNull { it.role == "user" } ?: return@launch
        if (c.runner.isRunning(id)) return@launch
        c.chats.deleteFrom(id, last.id + 1)
        c.runner.start(id)
    }

    fun edit(messageId: Long, newText: String) = viewModelScope.launch {
        if (c.runner.isRunning(id)) return@launch
        c.chats.updateMessageText(messageId, newText)
        c.chats.deleteFrom(id, messageId + 1)
        c.runner.start(id)
    }

    fun attach(uris: List<Uri>) {
        viewModelScope.launch {
            attaching = true
            val conv = conversation.value
            val provider = (conv?.providerId?.let { c.providers.provider(it) }) ?: c.providers.observeProviders().first().firstOrNull { it.isDefault }
            for (u in uris.take(6)) {
                val a = c.chats.prepareAttachment(id, u, provider?.nativeDocuments == true)
                if (a.kind == "unsupported") snack = "${a.name}: ${a.notices.joinToString(" ")}" else attachments.add(a)
            }
            attaching = false
        }
    }

    fun setModel(pid: String, mid: String) = viewModelScope.launch { c.chats.setModel(id, pid, mid); c.providers.markUsed(pid, mid) }
    fun setAgentMode(v: Boolean) = viewModelScope.launch { c.chats.setAgentMode(id, v) }
    fun rename(t: String) = viewModelScope.launch { c.chats.rename(id, t) }
    fun pin(v: Boolean) = viewModelScope.launch { c.chats.setPinned(id, v) }
    fun archive(v: Boolean) = viewModelScope.launch { c.chats.setArchived(id, v) }
    fun delete(done: () -> Unit) = viewModelScope.launch { c.runner.cancel(id); c.chats.delete(id); done() }
    fun approve(callId: String, d: ApprovalDecision) = c.runner.resolveApproval(id, callId, d)
    suspend fun exportMarkdown(): String = c.chats.exportMarkdown(id)

    fun createProjectForChat() = viewModelScope.launch {
        val title = conversation.value?.title?.takeIf { it != "New chat" } ?: "Chat project"
        val p = c.projects.create(title, ProjectKind.OTHER, useTemplate = false)
        c.chats.setProject(id, p.id)
    }
    fun attachProject(pid: String?) = viewModelScope.launch { c.chats.setProject(id, pid) }
    val projects = c.projects.observeProjects().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
}

@Composable
fun ChatScreen(conversationId: String, onBack: () -> Unit, onOpenProviders: () -> Unit, onOpenProject: (String) -> Unit) {
    val vm = containerViewModel(key = "chat-$conversationId") { ChatVm(it, conversationId) }
    val conv by vm.conversation.collectAsState()
    val messages by vm.messages.collectAsState()
    val run by vm.run.collectAsState()
    val modelLabel by vm.modelLabel.collectAsState()
    val projectName by vm.projectName.collectAsState()
    val projectList by vm.projects.collectAsState()
    val ctx = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val listState = rememberLazyListState()
    var menu by remember { mutableStateOf(false) }
    var picker by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<MessageEntity?>(null) }
    var projectMenu by remember { mutableStateOf(false) }
    val running = run?.running == true
    val picked = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris -> if (uris.isNotEmpty()) vm.attach(uris) }

    LaunchedEffect(vm.input) { delay(700); vm.saveDraft() }
    val streamLen = run?.streamingText?.length ?: 0
    LaunchedEffect(messages.size, streamLen / 40, running) {
        val count = listState.layoutInfo.totalItemsCount
        if (count > 0) listState.animateScrollToItem(count - 1)
    }

    val resultsById = remember(messages) { messages.filter { it.role == "tool" && it.toolCallId != null }.associateBy { it.toolCallId!! } }
    val lastAssistantId = messages.lastOrNull { it.role == "assistant" && it.text.isNotBlank() }?.id

    Scaffold(
        topBar = {
            androidx.compose.material3.TopAppBar(
                title = { Column { Text(conv?.title ?: "Chat", maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium); projectName?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) } } },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "More") }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem(text = { Text("Rename") }, onClick = { menu = false; renaming = true })
                        DropdownMenuItem(text = { Text(if (conv?.pinned == true) "Unpin" else "Pin") }, onClick = { menu = false; vm.pin(conv?.pinned != true) })
                        DropdownMenuItem(text = { Text("Archive") }, onClick = { menu = false; vm.archive(true); onBack() })
                        DropdownMenuItem(text = { Text("Export as Markdown") }, onClick = {
                            menu = false
                            vm.viewModelScope.launch {
                                val md = vm.exportMarkdown()
                                ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply { type = "text/markdown"; putExtra(Intent.EXTRA_TEXT, md); putExtra(Intent.EXTRA_SUBJECT, conv?.title ?: "Conversation") }, "Share conversation"))
                            }
                        })
                        DropdownMenuItem(text = { Text("Project") }, onClick = { menu = false; projectMenu = true })
                        DropdownMenuItem(text = { Text("Delete", color = MaterialTheme.colorScheme.error) }, onClick = { menu = false; deleting = true })
                    }
                    DropdownMenu(projectMenu, { projectMenu = false }) {
                        DropdownMenuItem(text = { Text("New project for this chat") }, onClick = { projectMenu = false; vm.createProjectForChat() })
                        projectList.forEach { p -> DropdownMenuItem(text = { Text(p.name) }, onClick = { projectMenu = false; vm.attachProject(p.id) }) }
                        if (conv?.projectId != null) DropdownMenuItem(text = { Text("Detach project") }, onClick = { projectMenu = false; vm.attachProject(null) })
                    }
                },
                colors = androidx.compose.material3.TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().imePadding()) {
            if (running) LinearProgressIndicator(Modifier.fillMaxWidth())
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = listState, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (conv?.agentMode == true && conv?.projectId == null && messages.isEmpty()) item("project-hint") {
                    InfoCard("No project attached", "Agent mode can create and edit files inside a project. Attach one from the menu (top right) or just chat without files.") {
                        TextButton(onClick = { vm.createProjectForChat() }) { Text("Create a project for this chat") }
                    }
                }
                if (messages.isEmpty() && !running) item("empty") { Text("Ask anything, or describe what you want built.", Modifier.padding(24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
                items(messages.filter { it.role != "tool" }, key = { it.id }) { m ->
                    when (m.role) {
                        "user" -> UserBubble(m, onCopy = { clipboard.setText(AnnotatedString(m.text)) }, onEdit = { if (!running) editing = m })
                        else -> AssistantBlock(m, resultsById, canRegenerate = m.id == lastAssistantId && !running, onCopy = { clipboard.setText(AnnotatedString(m.text)) }, onRegenerate = { vm.regenerate() })
                    }
                }
                run?.let { r ->
                    if (r.plan.isNotEmpty()) item("plan") { PlanCard(r) }
                    if (r.streamingReasoning.isNotBlank()) item("reasoning") { ReasoningCard(r.streamingReasoning) }
                    if (r.streamingText.isNotBlank()) item("stream") { Box(Modifier.fillMaxWidth()) { MarkdownView(r.streamingText) } }
                    else if (r.running && r.activeTool == null && r.pendingApproval == null) item("thinking") {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) { CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp); Text("Working…", color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                    r.activeTool?.let { t -> item("active") { Chip("Running $t…") } }
                    r.notice?.let { n -> item("notice") { Text(n, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary) } }
                    if (r.running && r.maxIterations > 0 && r.iteration > 0) item("iter") { Text("Step ${r.iteration} of up to ${r.maxIterations}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
            }
            vm.snack?.let { InfoCard("Attachment", it, Modifier.padding(horizontal = 12.dp), isError = true) { TextButton(onClick = { vm.snack = null }) { Text("Dismiss") } } }
            Composer(vm, conv?.agentMode != false, modelLabel, running, onPickFile = { picked.launch("*/*") }, onPickModel = { if (modelLabel == null) onOpenProviders() else picker = true })
        }
    }

    run?.pendingApproval?.let { req ->
        AlertDialog(
            onDismissRequest = {},
            title = { Text(req.title) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Chip(req.risk.label, color = if (req.risk == ToolRisk.EXTERNAL) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainerHighest)
                    Text(req.summary, style = MaterialTheme.typography.bodyMedium)
                    if (req.tainted) Text("This task has read untrusted content (web, repository or server output). Check that this action is what you asked for.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    Text(req.argsPreview, fontFamily = FontFamily.Monospace, fontSize = 12.sp, maxLines = 12, overflow = TextOverflow.Ellipsis)
                }
            },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End) {
                    TextButton(onClick = { vm.approve(req.callId, ApprovalDecision.ALLOW_ONCE) }) { Text("Allow once") }
                    if (req.canGrantForTask) TextButton(onClick = { vm.approve(req.callId, ApprovalDecision.ALLOW_FOR_TASK) }) { Text("Allow for this task") }
                }
            },
            dismissButton = { TextButton(onClick = { vm.approve(req.callId, ApprovalDecision.DENY) }) { Text("Deny", color = MaterialTheme.colorScheme.error) } },
        )
    }
    if (picker) ModelPickerSheet(conv?.providerId, conv?.modelId, onPick = { p, m -> vm.setModel(p, m) }, onManageProviders = onOpenProviders, onDismiss = { picker = false })
    if (renaming) TextInputDialog("Rename chat", conv?.title.orEmpty(), "Title", onConfirm = { vm.rename(it) }, onDismiss = { renaming = false })
    if (deleting) ConfirmDialog("Delete this chat?", "Messages and attachments are removed from this device.", "Delete", { vm.delete(onBack) }, { deleting = false }, destructive = true)
    editing?.let { m -> TextInputDialog("Edit message", m.text, "Message", "Resend", singleLine = false, onConfirm = { vm.edit(m.id, it) }, onDismiss = { editing = null }) }
}

@Composable
private fun UserBubble(m: MessageEntity, onCopy: () -> Unit, onEdit: () -> Unit) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
        Surface(shape = RoundedCornerShape(18.dp, 18.dp, 4.dp, 18.dp), color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.widthIn(max = 320.dp)) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                m.attachments.forEach { a ->
                    Chip("${if (a.kind == "image") "Image" else "File"}: ${a.name}" + (if (a.sizeBytes > 0) " (${formatBytes(a.sizeBytes)})" else ""), color = MaterialTheme.colorScheme.surface)
                    a.notices.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onPrimaryContainer) }
                }
                if (m.text.isNotBlank()) SelectionContainer { Text(m.text, color = MaterialTheme.colorScheme.onPrimaryContainer) }
            }
        }
        Row { IconButton(onClick = onCopy, Modifier.size(32.dp)) { Icon(Icons.Filled.ContentCopy, "Copy", Modifier.size(16.dp)) }; IconButton(onClick = onEdit, Modifier.size(32.dp)) { Icon(Icons.Filled.Edit, "Edit and resend", Modifier.size(16.dp)) } }
    }
}

@Composable
private fun AssistantBlock(m: MessageEntity, results: Map<String, MessageEntity>, canRegenerate: Boolean, onCopy: () -> Unit, onRegenerate: () -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!m.reasoning.isNullOrBlank()) ReasoningCard(m.reasoning)
        if (m.text.isNotBlank()) MarkdownView(m.text)
        m.toolCallsJson?.toToolCalls()?.forEach { call -> ToolCallCard(call, results[call.id]) }
        m.errorText?.let { InfoCard("Notice", it, isError = !it.startsWith("Stopped")) }
        if (m.text.isNotBlank()) Row {
            IconButton(onClick = onCopy, Modifier.size(32.dp)) { Icon(Icons.Filled.ContentCopy, "Copy", Modifier.size(16.dp)) }
            if (canRegenerate) IconButton(onClick = onRegenerate, Modifier.size(32.dp)) { Icon(Icons.Filled.Refresh, "Regenerate", Modifier.size(16.dp)) }
        }
        if (m.text.isBlank() && m.errorText != null && canRegenerate) TextButton(onClick = onRegenerate) { Text("Retry") }
    }
}

@Composable
private fun ToolCallCard(call: ToolCall, result: MessageEntity?) {
    var open by remember { mutableStateOf(false) }
    val status = when { result == null -> "No result"; result.isError -> "Error"; else -> "Done" }
    Card(Modifier.fillMaxWidth().animateContentSize(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.clickable { open = !open }.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Filled.Build, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                Text(call.name, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                Icon(if (result?.isError == true) Icons.Filled.Error else Icons.Filled.Check, null, Modifier.size(16.dp), tint = if (result?.isError == true) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.secondary)
                Text(status, style = MaterialTheme.typography.bodySmall)
                Icon(if (open) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, null, Modifier.size(18.dp))
            }
            if (open) {
                Text("Arguments", style = MaterialTheme.typography.labelMedium)
                SelectionContainer { Text(Jx.pretty(call.arguments).take(2000), fontFamily = FontFamily.Monospace, fontSize = 12.sp) }
                result?.let { Text("Result", style = MaterialTheme.typography.labelMedium); SelectionContainer { Text(it.text.take(4000), fontFamily = FontFamily.Monospace, fontSize = 12.sp) } }
            }
        }
    }
}

@Composable
private fun PlanCard(r: RunUiState) {
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Plan", style = MaterialTheme.typography.labelLarge)
            r.plan.forEach { s ->
                val mark = when (s.status) { PlanStatus.DONE -> "✓"; PlanStatus.IN_PROGRESS -> "▶"; PlanStatus.FAILED -> "✗"; PlanStatus.PENDING -> "○" }
                Text("$mark ${s.title}", style = MaterialTheme.typography.bodyMedium, color = if (s.status == PlanStatus.PENDING) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)
            }
        }
    }
}

@Composable
private fun ReasoningCard(text: String) {
    var open by remember { mutableStateOf(false) }
    Column(Modifier.clickable { open = !open }.animateContentSize()) {
        Text(if (open) "Reasoning (tap to hide)" else "Reasoning (tap to show)", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (open) Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Composer(vm: ChatVm, agentMode: Boolean, modelLabel: String?, running: Boolean, onPickFile: () -> Unit, onPickModel: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)) {
        Column(Modifier.navigationBarsPadding().padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (vm.attachments.isNotEmpty() || vm.attaching) androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                vm.attachments.forEach { a -> FilterChip(selected = true, onClick = { vm.attachments.remove(a) }, label = { Text(a.name, maxLines = 1) }, trailingIcon = { Icon(Icons.Filled.Close, "Remove", Modifier.size(14.dp)) }) }
                if (vm.attaching) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            }
            vm.attachments.flatMap { it.notices }.distinct().take(2).forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary) }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                FilterChip(selected = agentMode, onClick = { vm.setAgentMode(!agentMode) }, label = { Text(if (agentMode) "Agent" else "Chat") })
                OutlinedButton(onClick = onPickModel, modifier = Modifier.weight(1f).heightIn(min = 32.dp), contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 2.dp)) {
                    Text(modelLabel ?: "Set up a provider", maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium)
                }
            }
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                IconButton(onClick = onPickFile) { Icon(Icons.Filled.AttachFile, "Attach files") }
                OutlinedTextField(vm.input, { vm.input = it }, Modifier.weight(1f), placeholder = { Text(if (agentMode) "Describe a task…" else "Message…") }, maxLines = 6, shape = RoundedCornerShape(20.dp))
                if (running) FilledIconButton(onClick = { vm.stop() }) { Icon(Icons.Filled.Stop, "Stop") }
                else FilledIconButton(onClick = { vm.send() }, enabled = vm.input.isNotBlank() || vm.attachments.isNotEmpty()) { Icon(Icons.AutoMirrored.Filled.Send, "Send") }
            }
        }
    }
}
