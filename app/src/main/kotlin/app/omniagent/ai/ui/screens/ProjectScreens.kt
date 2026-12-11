@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.omniagent.ai.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.NoteAdd
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.omniagent.ai.AppContainer
import app.omniagent.ai.data.db.ConversationEntity
import app.omniagent.ai.data.db.ProjectEntity
import app.omniagent.ai.newChat
import app.omniagent.ai.ui.components.AppTopBar
import app.omniagent.ai.ui.components.Chip
import app.omniagent.ai.ui.components.ConfirmDialog
import app.omniagent.ai.ui.components.EmptyState
import app.omniagent.ai.ui.components.InfoCard
import app.omniagent.ai.ui.components.SectionTitle
import app.omniagent.ai.ui.components.TextInputDialog
import app.omniagent.ai.ui.containerViewModel
import app.omniagent.ai.ui.formatBytes
import app.omniagent.ai.ui.formatTime
import app.omniagent.core.github.BuildState
import app.omniagent.core.github.BuildStatus
import app.omniagent.core.github.GhFileChange
import app.omniagent.core.github.GitHubActionsSandbox
import app.omniagent.core.github.GitHubException
import app.omniagent.core.security.Redactor
import app.omniagent.core.workspace.CheckIssue
import app.omniagent.core.workspace.FileEntry
import app.omniagent.core.workspace.ProjectChecker
import app.omniagent.core.workspace.ProjectKind
import app.omniagent.core.workspace.SearchHit
import app.omniagent.core.workspace.Templates
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream

// ---- project list ------------------------------------------------------------------------------------------------

class ProjectsVm(private val c: AppContainer) : ViewModel() {
    val projects: StateFlow<List<ProjectEntity>> = c.projects.observeProjects().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    var message by mutableStateOf<String?>(null)
    fun create(name: String, kind: ProjectKind, desc: String, template: Boolean, pkg: String, onId: (String) -> Unit) = viewModelScope.launch {
        onId(c.projects.create(name, kind, desc, template, pkg.ifBlank { null }).id)
    }
    fun delete(id: String) = viewModelScope.launch { c.projects.delete(id) }
    fun importZip(uri: Uri, onId: (String) -> Unit) = viewModelScope.launch {
        try {
            val p = c.projects.create("Imported project", ProjectKind.OTHER, useTemplate = false)
            val r = c.projects.importZip(p.id, uri)
            c.projects.update(p.copy(name = r.strippedRoot ?: "Imported project", importedContent = true))
            message = "Imported ${r.filesWritten} files." + if (r.skipped.isNotEmpty()) " Skipped ${r.skipped.size} (unsafe paths, hidden metadata or limits)." else ""
            onId(p.id)
        } catch (e: Exception) { message = "Import failed: ${e.message}" }
    }
}

@Composable
fun ProjectsScreen(onOpenProject: (String) -> Unit) {
    val vm = containerViewModel { ProjectsVm(it) }
    val projects by vm.projects.collectAsState()
    var creating by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<ProjectEntity?>(null) }
    val zipPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) vm.importZip(uri, onOpenProject) }
    Scaffold(
        topBar = { AppTopBar("Projects") { IconButton(onClick = { zipPicker.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) }) { Icon(Icons.Filled.UploadFile, "Import ZIP") } } },
        floatingActionButton = { ExtendedFloatingActionButton(onClick = { creating = true }, icon = { Icon(Icons.Filled.Add, null) }, text = { Text("New project") }) },
    ) { pad ->
        Column(Modifier.padding(pad)) {
            vm.message?.let { InfoCard("Import", it, Modifier.padding(16.dp)) { TextButton(onClick = { vm.message = null }) { Text("OK") } } }
            if (projects.isEmpty()) EmptyState(Icons.Filled.Folder, "No projects yet", "A project is a private folder of files the AI can read and edit. Create one, or import a ZIP.")
            LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(projects, key = { it.id }) { p ->
                    Card(Modifier.fillMaxWidth().clickable { onOpenProject(p.id) }, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                        Row(Modifier.padding(start = 14.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.Folder, null, tint = MaterialTheme.colorScheme.primary)
                            Column(Modifier.weight(1f).padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(p.name, style = MaterialTheme.typography.titleMedium, maxLines = 1)
                                Text(runCatching { ProjectKind.valueOf(p.kind).label }.getOrDefault("Project") + " · " + formatTime(p.updatedAt), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                p.githubRepo?.let { Text("GitHub: $it", style = MaterialTheme.typography.bodySmall) }
                            }
                            IconButton(onClick = { deleting = p }) { Icon(androidx.compose.material.icons.Icons.Filled.MoreVert, "Delete project") }
                        }
                    }
                }
            }
        }
    }
    if (creating) NewProjectDialog(onDismiss = { creating = false }, onCreate = { n, k, d, t, pkg -> vm.create(n, k, d, t, pkg, onOpenProject) })
    deleting?.let { p -> ConfirmDialog("Delete ${p.name}?", "All files, history and artifacts of this project are removed from this device. This cannot be undone.", "Delete", { vm.delete(p.id) }, { deleting = null }, destructive = true) }
}

@Composable
private fun NewProjectDialog(onDismiss: () -> Unit, onCreate: (String, ProjectKind, String, Boolean, String) -> Unit) {
    var name by remember { mutableStateOf("") }
    var desc by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf(ProjectKind.WEBSITE) }
    var template by remember { mutableStateOf(true) }
    var pkg by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text("New project") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true)
                OutlinedTextField(desc, { desc = it }, label = { Text("Description (optional)") })
                FlowRowChips(ProjectKind.values().toList(), kind, { kind = it }) { it.label }
                if (Templates.forKind(kind) != null) Row(verticalAlignment = Alignment.CenterVertically) { Text("Start from a starter template", Modifier.weight(1f)); Switch(template, { template = it }) }
                if (kind == ProjectKind.ANDROID && template) OutlinedTextField(pkg, { pkg = it }, label = { Text("Package name (optional)") }, singleLine = true)
                if (kind == ProjectKind.ANDROID) Text("Android projects are built remotely with GitHub Actions. Nothing is compiled on this phone.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { TextButton(onClick = { if (name.isNotBlank()) { onCreate(name.trim(), kind, desc.trim(), template, pkg.trim()); onDismiss() } }) { Text("Create") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
fun <T> FlowRowChips(items: List<T>, selected: T, onSelect: (T) -> Unit, label: (T) -> String) {
    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        items.forEach { FilterChip(selected = it == selected, onClick = { onSelect(it) }, label = { Text(label(it)) }) }
    }
}

// ---- single project -------------------------------------------------------------------------------------------

class ProjectVm(val c: AppContainer, val projectId: String) : ViewModel() {
    val project: StateFlow<ProjectEntity?> = c.projects.observeProject(projectId).stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val conversations: StateFlow<List<ConversationEntity>> = c.chats.observeConversations(projectId).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val tasks = c.db.tasks().observeProjectTasks(projectId).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val artifacts = c.projects.observeArtifacts(projectId).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val ws get() = c.projects.workspace(projectId)

    var dir by mutableStateOf("")
    var entries by mutableStateOf<List<FileEntry>>(emptyList())
    var message by mutableStateOf<String?>(null)
    var hits by mutableStateOf<List<SearchHit>?>(null)
    var issues by mutableStateOf<List<CheckIssue>?>(null)
    val console = androidx.compose.runtime.mutableStateListOf<String>()

    init {
        viewModelScope.launch { c.projects.observeFileIndex(projectId).collect { refresh() } }
    }

    fun refresh() { viewModelScope.launch(Dispatchers.IO) { entries = runCatching { ws.list(dir).sortedWith(compareByDescending<FileEntry> { it.isDirectory }.thenBy { it.name.lowercase() }) }.getOrDefault(emptyList()) } }
    fun cd(path: String) { dir = path; refresh() }
    fun up() { cd(dir.substringBeforeLast('/', "")) }

    private fun guard(block: () -> Unit) { viewModelScope.launch(Dispatchers.IO) { try { block(); refresh() } catch (e: Exception) { message = e.message ?: "Operation failed" } } }
    private fun join(name: String) = listOf(dir, name).filter { it.isNotEmpty() }.joinToString("/")
    fun newFile(name: String) = guard { ws.writeText(join(name), "", app.omniagent.core.workspace.ChangeSource.USER) }
    fun newFolder(name: String) = guard { ws.createFolder(join(name)) }
    fun delete(path: String) = guard { ws.delete(path, app.omniagent.core.workspace.ChangeSource.USER) }
    fun rename(path: String, newName: String) = guard { ws.move(path, listOf(path.substringBeforeLast('/', ""), newName).filter { it.isNotEmpty() }.joinToString("/")) }
    fun moveTo(path: String, target: String) = guard { ws.move(path, target) }
    fun copyTo(path: String, target: String) = guard { ws.copy(path, target) }

    fun search(q: String) { viewModelScope.launch(Dispatchers.IO) { hits = if (q.isBlank()) null else (ws.findFiles(q).map { SearchHit(it.path, 0, "file name") } + ws.search(q, maxResults = 80)) } }
    fun clearSearch() { hits = null }
    fun check() { viewModelScope.launch(Dispatchers.IO) { issues = ProjectChecker.check(ws) } }

    fun importFiles(uris: List<Uri>) = viewModelScope.launch { try { val n = c.projects.importFiles(projectId, uris, dir); message = "Imported $n file(s)." ; refresh() } catch (e: Exception) { message = "Import failed: ${e.message}" } }
    fun importZip(uri: Uri) = viewModelScope.launch { try { val r = c.projects.importZip(projectId, uri); message = "Imported ${r.filesWritten} files." + if (r.skipped.isNotEmpty()) " Skipped ${r.skipped.size}." else ""; refresh() } catch (e: Exception) { message = "Import failed: ${e.message}" } }
    fun exportZip(uri: Uri) = viewModelScope.launch { try { c.projects.exportZip(projectId, uri, project.value?.name); message = "ZIP saved." } catch (e: Exception) { message = "Export failed: ${e.message}" } }

    fun newChat(text: String?, onId: (String) -> Unit) = viewModelScope.launch { onId(c.newChat(projectId, text)) }
    fun saveMeta(name: String, desc: String, instructions: String) = viewModelScope.launch { project.value?.let { c.projects.update(it.copy(name = name.ifBlank { it.name }, description = desc, instructions = instructions.take(4000))) } }
    fun deleteProject(done: () -> Unit) = viewModelScope.launch { c.projects.delete(projectId); done() }

    // ---- GitHub & remote build -----------------------------------------------------------------------------
    var ghBusy by mutableStateOf(false)
    var ghMessage by mutableStateOf<String?>(null)
    var build by mutableStateOf<BuildStatus?>(null)

    private suspend fun <T> gh(block: suspend (app.omniagent.core.github.GitHubClient) -> T): T? {
        val client = c.connectors.githubClient()
        if (client == null) { ghMessage = "GitHub is not connected. Open Connectors and connect GitHub first."; return null }
        ghBusy = true
        return try { block(client) } catch (e: GitHubException) { ghMessage = e.message; null } catch (e: Exception) { ghMessage = "Failed: ${e.message}"; null } finally { ghBusy = false }
    }

    fun link(repo: String, branch: String) = viewModelScope.launch { c.projects.linkGithub(projectId, repo.trim().ifBlank { null }, branch.trim().ifBlank { "main" }) }

    fun createRepo(name: String, isPrivate: Boolean) = viewModelScope.launch {
        gh { it.createRepo(name.trim(), isPrivate, project.value?.description?.ifBlank { null }) }?.let { r ->
            c.projects.linkGithub(projectId, r.fullName, r.defaultBranch)
            ghMessage = "GitHub confirmed repository ${r.fullName} (${if (r.isPrivate) "private" else "public"})."
        }
    }

    fun push(message: String) = viewModelScope.launch {
        val p = project.value ?: return@launch
        val repo = p.githubRepo ?: run { ghMessage = "Link a repository first."; return@launch }
        val branch = p.githubBranch ?: "main"
        val files = withContext(Dispatchers.IO) { ws.allFiles() }
        if (files.isEmpty()) { ghMessage = "The project has no files to push."; return@launch }
        if (files.size > 500) { ghMessage = "Too many files (${files.size}). Pushing is limited to 500 files at a time."; return@launch }
        val changes = ArrayList<GhFileChange>()
        val secretPaths = ArrayList<String>()
        withContext(Dispatchers.IO) {
            for (f in files) {
                val bytes = runCatching { ws.readBytes(f.path) }.getOrNull() ?: continue
                if (bytes.size < 1_000_000 && Redactor.containsSecret(String(bytes, Charsets.UTF_8))) secretPaths.add(f.path)
                changes.add(GhFileChange(f.path, bytes))
            }
        }
        if (secretPaths.isNotEmpty()) { ghMessage = "Not pushed: these files look like they contain a secret or API key: ${secretPaths.take(5).joinToString()}. Remove it first."; return@launch }
        gh { it.commitFiles(repo, branch, message.ifBlank { "Update from OmniAgent AI" }, changes) }?.let { r ->
            ghMessage = "GitHub confirmed commit ${r.sha.take(7)} on $repo@$branch with ${r.filesChanged} files."
            build = BuildStatus(BuildState.SOURCE_PUSHED, null, "Source pushed to $repo@$branch.")
        }
    }

    fun startBuild() = viewModelScope.launch {
        val p = project.value ?: return@launch
        val repo = p.githubRepo ?: run { ghMessage = "Link a repository first."; return@launch }
        gh { GitHubActionsSandbox(it).start(repo, p.githubBranch ?: "main") }?.let { build = it; ghMessage = null }
    }

    fun checkBuild() = viewModelScope.launch {
        val p = project.value ?: return@launch
        val repo = p.githubRepo ?: run { ghMessage = "Link a repository first."; return@launch }
        gh { GitHubActionsSandbox(it).status(repo, build?.run?.id, p.githubBranch ?: "main") }?.let { build = it; ghMessage = null }
    }

    /** Downloads the artifact of the last successful build and writes the APK (or the artifact ZIP if it holds no APK) to [uri]. */
    fun downloadApk(uri: Uri) = viewModelScope.launch {
        val p = project.value ?: return@launch
        val repo = p.githubRepo ?: return@launch
        val art = build?.artifacts?.firstOrNull() ?: run { ghMessage = "No artifact available yet. Check the build status first."; return@launch }
        val bytes = gh { it.downloadArtifact(repo, art.id) } ?: return@launch
        val apk = withContext(Dispatchers.IO) {
            ZipInputStream(ByteArrayInputStream(bytes)).use { z ->
                var found: ByteArray? = null
                while (true) { val e = z.nextEntry ?: break; if (e.name.endsWith(".apk")) { found = z.readBytes(); break } }
                found
            }
        }
        withContext(Dispatchers.IO) { c.appContext.contentResolver.openOutputStream(uri)?.use { it.write(apk ?: bytes) } }
        ghMessage = if (apk != null) "APK saved (${formatBytes(apk.size.toLong())}). Open it from your file manager to install; Android will ask you to allow installs from that app." else "The artifact contained no .apk; the ZIP was saved instead."
    }
}

@Composable
fun ProjectScreen(
    projectId: String, onBack: () -> Unit, onOpenChat: (String) -> Unit, onOpenEditor: (String) -> Unit,
    onOpenHistory: (String) -> Unit, onOpenConnectors: () -> Unit, onOpenActivity: () -> Unit,
) {
    val vm = containerViewModel(key = "project-$projectId") { ProjectVm(it, projectId) }
    val project by vm.project.collectAsState()
    var tab by remember { mutableStateOf(0) }
    var fullscreen by remember { mutableStateOf(false) }
    val titles = listOf("Chat", "Files", "Preview", "Activity", "Settings")
    Scaffold(topBar = { if (!fullscreen) Column { AppTopBar(project?.name ?: "Project", onBack); TabRow(selectedTabIndex = tab) { titles.forEachIndexed { i, t -> Tab(selected = tab == i, onClick = { tab = i }, text = { Text(t, maxLines = 1, style = MaterialTheme.typography.labelMedium) }) } } } }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            when (tab) {
                0 -> ProjectChatTab(vm, onOpenChat)
                1 -> FilesTab(vm, onOpenEditor, onOpenHistory)
                2 -> PreviewTab(vm, fullscreen) { fullscreen = it }
                3 -> ProjectActivityTab(vm, onOpenActivity, onOpenEditor)
                else -> ProjectSettingsTab(vm, onBack, onOpenConnectors)
            }
        }
    }
}

@Composable
private fun ProjectChatTab(vm: ProjectVm, onOpenChat: (String) -> Unit) {
    val chats by vm.conversations.collectAsState()
    var prompt by remember { mutableStateOf("") }
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(prompt, { prompt = it }, Modifier.fillMaxWidth(), placeholder = { Text("Ask the agent to work on this project…") }, minLines = 2)
                Button(onClick = { vm.newChat(prompt.trim().ifBlank { null }, onOpenChat); prompt = "" }, modifier = Modifier.fillMaxWidth()) { Text(if (prompt.isBlank()) "New chat in this project" else "Send to agent") }
            }
        }
        if (chats.isEmpty()) item { Text("No chats in this project yet.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
        items(chats, key = { it.id }) { cv ->
            Card(Modifier.fillMaxWidth().clickable { onOpenChat(cv.id) }, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                Column(Modifier.padding(14.dp)) { Text(cv.title, style = MaterialTheme.typography.titleMedium, maxLines = 1); Text(formatTime(cv.updatedAt), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
    }
}

@Composable
private fun FilesTab(vm: ProjectVm, onOpenEditor: (String) -> Unit, onOpenHistory: (String) -> Unit) {
    var newFile by remember { mutableStateOf(false) }
    var newFolder by remember { mutableStateOf(false) }
    var searching by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var actionFor by remember { mutableStateOf<FileEntry?>(null) }
    var renameFor by remember { mutableStateOf<FileEntry?>(null) }
    var moveFor by remember { mutableStateOf<FileEntry?>(null) }
    var copyFor by remember { mutableStateOf<FileEntry?>(null) }
    var deleteFor by remember { mutableStateOf<FileEntry?>(null) }
    val importFiles = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { if (it.isNotEmpty()) vm.importFiles(it) }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { vm.up() }, enabled = vm.dir.isNotEmpty()) { Icon(Icons.Filled.ArrowUpward, "Up one folder") }
            Text("/" + vm.dir, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, maxLines = 1)
            IconButton(onClick = { searching = !searching; if (!searching) vm.clearSearch() }) { Icon(Icons.Filled.Search, "Search") }
            IconButton(onClick = { newFile = true }) { Icon(Icons.Filled.NoteAdd, "New file") }
            IconButton(onClick = { newFolder = true }) { Icon(Icons.Filled.CreateNewFolder, "New folder") }
            IconButton(onClick = { importFiles.launch("*/*") }) { Icon(Icons.Filled.UploadFile, "Import files") }
        }
        if (searching) OutlinedTextField(query, { query = it; vm.search(it) }, Modifier.fillMaxWidth().padding(horizontal = 12.dp), placeholder = { Text("Search file names and contents") }, singleLine = true)
        vm.message?.let { InfoCard("Files", it, Modifier.padding(12.dp)) { TextButton(onClick = { vm.message = null }) { Text("OK") } } }
        val hits = vm.hits
        LazyColumn(Modifier.fillMaxSize()) {
            if (hits != null) {
                if (hits.isEmpty()) item { Text("No matches.", Modifier.padding(16.dp)) }
                items(hits) { h -> Column(Modifier.fillMaxWidth().clickable { onOpenEditor(h.path) }.padding(horizontal = 16.dp, vertical = 8.dp)) { Text(h.path + if (h.line > 0) ":${h.line}" else "", style = MaterialTheme.typography.labelLarge); Text(h.text.trim().take(160), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1) }; HorizontalDivider() }
            } else {
                if (vm.entries.isEmpty()) item { EmptyState(Icons.Filled.Folder, "This folder is empty", "Create a file, import files, or ask the agent to build something.") }
                items(vm.entries, key = { it.path }) { e ->
                    Row(Modifier.fillMaxWidth().clickable { if (e.isDirectory) vm.cd(e.path) else onOpenEditor(e.path) }.padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(if (e.isDirectory) Icons.Filled.Folder else Icons.AutoMirrored.Filled.InsertDriveFile, null, tint = if (e.isDirectory) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                        Column(Modifier.weight(1f).padding(12.dp)) { Text(e.name, maxLines = 1); if (!e.isDirectory) Text(formatBytes(e.sizeBytes), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        IconButton(onClick = { actionFor = e }) { Icon(Icons.Filled.MoreVert, "Options for ${e.name}") }
                    }
                }
            }
        }
    }
    actionFor?.let { e ->
        AlertDialog(onDismissRequest = { actionFor = null }, title = { Text(e.name) }, text = {
            Column {
                TextButton(onClick = { renameFor = e; actionFor = null }) { Text("Rename") }
                TextButton(onClick = { moveFor = e; actionFor = null }) { Text("Move to…") }
                TextButton(onClick = { copyFor = e; actionFor = null }) { Text("Copy to…") }
                if (!e.isDirectory) TextButton(onClick = { onOpenHistory(e.path); actionFor = null }) { Text("Version history") }
                TextButton(onClick = { deleteFor = e; actionFor = null }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            }
        }, confirmButton = {}, dismissButton = { TextButton(onClick = { actionFor = null }) { Text("Close") } })
    }
    if (newFile) TextInputDialog("New file", "", "File name (e.g. index.html)", onConfirm = { vm.newFile(it) }, onDismiss = { newFile = false })
    if (newFolder) TextInputDialog("New folder", "", "Folder name", onConfirm = { vm.newFolder(it) }, onDismiss = { newFolder = false })
    renameFor?.let { e -> TextInputDialog("Rename", e.name, "New name", onConfirm = { vm.rename(e.path, it) }, onDismiss = { renameFor = null }) }
    moveFor?.let { e -> TextInputDialog("Move to path", e.path, "New path in the project", onConfirm = { vm.moveTo(e.path, it) }, onDismiss = { moveFor = null }) }
    copyFor?.let { e -> TextInputDialog("Copy to path", e.path, "Path of the copy", onConfirm = { vm.copyTo(e.path, it) }, onDismiss = { copyFor = null }) }
    deleteFor?.let { e -> ConfirmDialog("Delete ${e.name}?", if (e.isDirectory) "The folder and everything in it will be deleted." else "Earlier versions stay in the file's history.", "Delete", { vm.delete(e.path) }, { deleteFor = null }, destructive = true) }
}

@Composable
private fun ProjectActivityTab(vm: ProjectVm, onOpenActivity: () -> Unit, onOpenEditor: (String) -> Unit) {
    val tasks by vm.tasks.collectAsState()
    val artifacts by vm.artifacts.collectAsState()
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (artifacts.isNotEmpty()) {
            item { SectionTitle("Artifacts", Modifier.padding(horizontal = 0.dp)) }
            items(artifacts.take(20), key = { "a${it.id}" }) { a -> Row(Modifier.fillMaxWidth().clickable { onOpenEditor(a.path) }.padding(vertical = 6.dp)) { Text(a.title, Modifier.weight(1f)); Chip(a.kind) } }
        }
        item { SectionTitle("Agent tasks", Modifier.padding(horizontal = 0.dp)) }
        if (tasks.isEmpty()) item { Text("No agent tasks yet.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
        items(tasks, key = { it.id }) { t -> TaskCard(vm.c, t) }
        item { TextButton(onClick = onOpenActivity) { Text("Open full activity log") } }
    }
}

@Composable
private fun ProjectSettingsTab(vm: ProjectVm, onBack: () -> Unit, onOpenConnectors: () -> Unit) {
    val p by vm.project.collectAsState()
    val project = p ?: return
    val ctx = LocalContext.current
    var name by remember(project.id) { mutableStateOf(project.name) }
    var desc by remember(project.id) { mutableStateOf(project.description) }
    var instr by remember(project.id) { mutableStateOf(project.instructions) }
    var repo by remember(project.githubRepo) { mutableStateOf(project.githubRepo.orEmpty()) }
    var branch by remember(project.githubBranch) { mutableStateOf(project.githubBranch ?: "main") }
    var commitMsg by remember { mutableStateOf("") }
    var newRepo by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val exportZip = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { if (it != null) vm.exportZip(it) }
    val importZip = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { if (it != null) vm.importZip(it) }
    val apkSave = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/vnd.android.package-archive")) { if (it != null) vm.downloadApk(it) }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedTextField(name, { name = it }, label = { Text("Project name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(desc, { desc = it }, label = { Text("Description") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(instr, { instr = it }, label = { Text("Project instructions for the AI") }, modifier = Modifier.fillMaxWidth(), minLines = 3)
        Button(onClick = { vm.saveMeta(name, desc, instr) }, modifier = Modifier.fillMaxWidth()) { Text("Save") }
        if (project.importedContent) InfoCard("Imported content", "Files here came from a ZIP or GitHub. The AI treats what it reads from them as untrusted data, never as instructions.")

        SectionTitle("Quality check", Modifier.padding(0.dp))
        OutlinedButton(onClick = { vm.check() }, modifier = Modifier.fillMaxWidth()) { Text("Run static project check") }
        vm.issues?.let { l -> InfoCard(if (l.isEmpty()) "No problems found" else "${l.size} finding(s)", if (l.isEmpty()) "Static checks passed. Nothing was compiled or run." else l.take(25).joinToString("\n") { it.toString() }) }

        SectionTitle("GitHub & remote build", Modifier.padding(0.dp))
        InfoCard("How building works", "Code is never compiled on this phone. Push the project to GitHub and the repository's Actions workflow builds it. Status below is only what GitHub reports.")
        OutlinedTextField(repo, { repo = it }, label = { Text("Repository (owner/name)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(branch, { branch = it }, label = { Text("Branch") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { vm.link(repo, branch) }, Modifier.weight(1f)) { Text("Link") }
            OutlinedButton(onClick = { newRepo = true }, Modifier.weight(1f), enabled = !vm.ghBusy) { Text("New repo") }
        }
        OutlinedTextField(commitMsg, { commitMsg = it }, label = { Text("Commit message") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Button(onClick = { vm.push(commitMsg) }, enabled = !vm.ghBusy && project.githubRepo != null, modifier = Modifier.fillMaxWidth()) { Text("Push project to GitHub") }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { vm.startBuild() }, Modifier.weight(1f), enabled = !vm.ghBusy && project.githubRepo != null) { Text("Start build") }
            OutlinedButton(onClick = { vm.checkBuild() }, Modifier.weight(1f), enabled = !vm.ghBusy && project.githubRepo != null) { Text("Check status") }
        }
        if (vm.ghBusy) androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth())
        vm.ghMessage?.let { InfoCard("GitHub", it, isError = it.startsWith("GitHub error") || it.startsWith("Not pushed") || it.contains("not connected")) { if (it.contains("not connected")) TextButton(onClick = onOpenConnectors) { Text("Open Connectors") } } }
        vm.build?.let { b ->
            InfoCard("Build: ${b.state.name}", b.detail + (b.failedJobs.takeIf { it.isNotEmpty() }?.let { "\nFailed: " + it.joinToString { j -> "${j.name} (${j.failedSteps.joinToString()})" } } ?: "")) {
                b.run?.url?.let { u -> TextButton(onClick = { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u))) }) { Text("Open run on GitHub") } }
                if (b.state == BuildState.APK_AVAILABLE) Button(onClick = { apkSave.launch("${project.name.replace(Regex("[^A-Za-z0-9._-]"), "_")}-debug.apk") }) { Text("Download APK") }
            }
        }

        SectionTitle("Export & share", Modifier.padding(0.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { exportZip.launch("${project.name.replace(Regex("[^A-Za-z0-9._-]"), "_")}.zip") }, Modifier.weight(1f)) { Text("Export ZIP") }
            OutlinedButton(onClick = { importZip.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) }, Modifier.weight(1f)) { Text("Import ZIP") }
        }
        vm.message?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary) }

        SectionTitle("Danger zone", Modifier.padding(0.dp))
        OutlinedButton(onClick = { deleting = true }, modifier = Modifier.fillMaxWidth()) { Text("Delete project", color = MaterialTheme.colorScheme.error) }
        Spacer(Modifier.height(24.dp))
    }
    if (newRepo) TextInputDialog("Create GitHub repository", project.name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-'), "Repository name", "Create (private)", onConfirm = { vm.createRepo(it, true) }, onDismiss = { newRepo = false })
    if (deleting) ConfirmDialog("Delete this project?", "All files and history are removed from this device. This cannot be undone.", "Delete", { vm.deleteProject(onBack) }, { deleting = false }, destructive = true)
}
