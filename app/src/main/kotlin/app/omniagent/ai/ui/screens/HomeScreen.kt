@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.omniagent.ai.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.omniagent.ai.AppContainer
import app.omniagent.ai.data.db.ConversationEntity
import app.omniagent.ai.data.db.ProjectEntity
import app.omniagent.ai.newChat
import app.omniagent.ai.ui.components.ConfirmDialog
import app.omniagent.ai.ui.components.EmptyState
import app.omniagent.ai.ui.components.InfoCard
import app.omniagent.ai.ui.components.SectionTitle
import app.omniagent.ai.ui.components.TextInputDialog
import app.omniagent.ai.ui.containerViewModel
import app.omniagent.ai.ui.formatTime
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class HomeVm(private val c: AppContainer) : ViewModel() {
    val conversations: StateFlow<List<ConversationEntity>> = c.chats.observeConversations(null).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val archived: StateFlow<List<ConversationEntity>> = c.chats.observeArchived().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val projects: StateFlow<List<ProjectEntity>> = c.projects.observeProjects().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val hasProvider: StateFlow<Boolean?> = c.providers.observeProviders().map<List<app.omniagent.ai.data.db.ProviderEntity>, Boolean?> { it.isNotEmpty() }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    var results by mutableStateOf<List<ConversationEntity>?>(null)

    fun search(q: String) = viewModelScope.launch { results = if (q.isBlank()) null else c.chats.search(q) }
    fun start(text: String?, onId: (String) -> Unit) = viewModelScope.launch { onId(c.newChat(null, text)) }
    fun pin(x: ConversationEntity) = viewModelScope.launch { c.chats.setPinned(x.id, !x.pinned) }
    fun archive(x: ConversationEntity, v: Boolean) = viewModelScope.launch { c.chats.setArchived(x.id, v) }
    fun rename(x: ConversationEntity, t: String) = viewModelScope.launch { c.chats.rename(x.id, t) }
    fun delete(x: ConversationEntity) = viewModelScope.launch { c.chats.delete(x.id) }
}

private val suggestions = listOf(
    "Build a landing page for my coffee shop",
    "Create an Android app project with a notes screen",
    "Explain how OAuth device flow works",
    "Review the files in my project and suggest fixes",
)

@Composable
fun HomeScreen(onOpenChat: (String) -> Unit, onOpenProviders: () -> Unit, onOpenProject: (String) -> Unit, onOpenProjects: () -> Unit, onOpenCouncil: () -> Unit) {
    val vm = containerViewModel { HomeVm(it) }
    val chats by vm.conversations.collectAsState()
    val archived by vm.archived.collectAsState()
    val projects by vm.projects.collectAsState()
    val hasProvider by vm.hasProvider.collectAsState()
    var prompt by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("") }
    var showArchive by remember { mutableStateOf(false) }
    LaunchedEffect(query) { vm.search(query) }

    Scaffold { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Filled.AutoAwesome, null, tint = MaterialTheme.colorScheme.primary)
                        Text("OmniAgent AI", style = MaterialTheme.typography.headlineMedium)
                    }
                    Text("One AI workspace. Your models. Your tools. Your projects.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (hasProvider == false) item {
                InfoCard("Connect your first model", "Add an API key for NVIDIA NIM, OpenRouter, OpenAI, Gemini, Anthropic or a custom endpoint. Nothing is sent anywhere until you do.") {
                    Button(onClick = onOpenProviders) { Text("Add provider") }
                }
            }
            item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedTextField(prompt, { prompt = it }, Modifier.fillMaxWidth(), placeholder = { Text("What do you want to build or ask?") }, minLines = 2, maxLines = 6)
                        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            suggestions.forEach { s -> SuggestionChip(onClick = { prompt = s }, label = { Text(s, maxLines = 1) }) }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { if (hasProvider == false) onOpenProviders() else vm.start(prompt.trim().ifBlank { null }, onOpenChat); prompt = "" }, modifier = Modifier.weight(1f)) { Text(if (prompt.isBlank()) "New chat" else "Start") }
                        }
                    }
                }
            }
            item {
                Card(Modifier.fillMaxWidth().clickable { onOpenCouncil() }, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                    Column(Modifier.padding(14.dp)) {
                        Text("AI Council", style = MaterialTheme.typography.titleMedium)
                        Text("Several models, each with a role, work on one task in a shared workspace.", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            if (projects.isNotEmpty()) {
                item { Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) { Text("Recent projects", style = MaterialTheme.typography.titleMedium); TextButton(onClick = onOpenProjects) { Text("See all") } } }
                items(projects.take(3), key = { "p" + it.id }) { p ->
                    Card(Modifier.fillMaxWidth().clickable { onOpenProject(p.id) }, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Icon(Icons.Filled.Folder, null, tint = MaterialTheme.colorScheme.primary)
                            Column { Text(p.name, style = MaterialTheme.typography.titleMedium); Text("Updated ${formatTime(p.updatedAt)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        }
                    }
                }
            }
            item { Text("Conversations", style = MaterialTheme.typography.titleMedium) }
            item { OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), placeholder = { Text("Search conversations") }, leadingIcon = { Icon(Icons.Filled.Search, null) }, singleLine = true) }
            val shown = vm.results ?: chats
            if (shown.isEmpty()) item { Text(if (vm.results != null) "No conversations match." else "No conversations yet.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            items(shown, key = { "c" + it.id }) { cv -> ConversationRow(cv, vm, onOpenChat) }
            if (archived.isNotEmpty()) {
                item { TextButton(onClick = { showArchive = !showArchive }) { Text(if (showArchive) "Hide archived (${archived.size})" else "Show archived (${archived.size})") } }
                if (showArchive) items(archived, key = { "a" + it.id }) { cv ->
                    Row(Modifier.fillMaxWidth().clickable { onOpenChat(cv.id) }, verticalAlignment = Alignment.CenterVertically) {
                        Text(cv.title, Modifier.weight(1f), maxLines = 1)
                        TextButton(onClick = { vm.archive(cv, false) }) { Text("Restore") }
                    }
                }
            }
        }
    }
}

@Composable
private fun ConversationRow(cv: ConversationEntity, vm: HomeVm, onOpen: (String) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth().clickable { onOpen(cv.id) }, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Row(Modifier.padding(start = 14.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (cv.pinned) Icon(Icons.Filled.PushPin, "Pinned", Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
            Column(Modifier.weight(1f).padding(start = if (cv.pinned) 8.dp else 0.dp)) {
                Text(cv.title, style = MaterialTheme.typography.titleMedium, maxLines = 1)
                Text(formatTime(cv.updatedAt) + (cv.modelId?.let { " · $it" } ?: ""), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
            IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "Conversation options") }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem(text = { Text(if (cv.pinned) "Unpin" else "Pin") }, onClick = { menu = false; vm.pin(cv) })
                DropdownMenuItem(text = { Text("Rename") }, onClick = { menu = false; renaming = true })
                DropdownMenuItem(text = { Text("Archive") }, onClick = { menu = false; vm.archive(cv, true) })
                DropdownMenuItem(text = { Text("Delete", color = MaterialTheme.colorScheme.error) }, onClick = { menu = false; deleting = true })
            }
        }
    }
    if (renaming) TextInputDialog("Rename chat", cv.title, "Title", onConfirm = { vm.rename(cv, it) }, onDismiss = { renaming = false })
    if (deleting) ConfirmDialog("Delete this chat?", "Messages and attachments are removed from this device.", "Delete", { vm.delete(cv) }, { deleting = false }, destructive = true)
}
