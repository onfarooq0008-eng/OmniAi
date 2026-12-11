@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.omniagent.ai.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.History
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.omniagent.ai.AppContainer
import app.omniagent.ai.data.db.FileVersionEntity
import app.omniagent.ai.ui.components.AppTopBar
import app.omniagent.ai.ui.components.Chip
import app.omniagent.ai.ui.components.EmptyState
import app.omniagent.ai.ui.components.InfoCard
import app.omniagent.ai.ui.containerViewModel
import app.omniagent.ai.ui.formatTime
import app.omniagent.core.workspace.DiffKind
import app.omniagent.core.workspace.DiffLine
import app.omniagent.core.workspace.LineDiff
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class HistoryVm(private val c: AppContainer, val projectId: String, val path: String) : ViewModel() {
    val versions: StateFlow<List<FileVersionEntity>> = c.projects.observeVersions(projectId, path).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    var selected by mutableStateOf<FileVersionEntity?>(null)
    var diff by mutableStateOf<List<DiffLine>>(emptyList())
    var message by mutableStateOf<String?>(null)

    fun select(v: FileVersionEntity) = viewModelScope.launch {
        selected = v
        diff = withContext(Dispatchers.IO) {
            val current = runCatching { c.projects.workspace(projectId).readTextOrNull(path) }.getOrNull().orEmpty()
            LineDiff.diff(v.content.orEmpty(), current)
        }
    }

    fun restore() = viewModelScope.launch {
        val v = selected ?: return@launch
        message = if (c.projects.restoreVersion(projectId, v.id)) "Restored. The current text was kept as a new history entry." else "This entry has no earlier text to restore."
        select(v)
    }
}

@Composable
fun HistoryScreen(projectId: String, path: String, onBack: () -> Unit) {
    val vm = containerViewModel(key = "hist-$projectId-$path") { HistoryVm(it, projectId, path) }
    val versions by vm.versions.collectAsState()
    Scaffold(topBar = { AppTopBar("History: ${path.substringAfterLast('/')}", onBack) }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            if (versions.isEmpty()) { EmptyState(Icons.Filled.History, "No earlier versions", "Every change made by you, the AI or an import is saved here, so you can compare and restore."); return@Column }
            Text("Each entry holds the text from before a change. Tap one to compare it with the current file.", Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            LazyColumn(Modifier.height(190.dp)) {
                items(versions, key = { it.id }) { v ->
                    Row(Modifier.fillMaxWidth().clickable { vm.select(v) }.background(if (vm.selected?.id == v.id) MaterialTheme.colorScheme.surfaceContainerHigh else Color.Transparent).padding(horizontal = 16.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(formatTime(v.createdAt), Modifier.weight(1f))
                        Chip(v.label ?: v.source.lowercase())
                    }
                    HorizontalDivider()
                }
            }
            vm.message?.let { InfoCard("History", it, Modifier.padding(12.dp)) }
            if (vm.selected != null) {
                val added = vm.diff.count { it.kind == DiffKind.ADD }; val removed = vm.diff.count { it.kind == DiffKind.REMOVE }
                Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Current vs selected: +$added −$removed", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                    Button(onClick = { vm.restore() }, enabled = vm.selected?.content != null) { Text("Restore this version") }
                }
                val shown = LineDiff.hunks(vm.diff).flatten()
                LazyColumn(Modifier.weight(1f).fillMaxWidth().horizontalScroll(rememberScrollState())) {
                    items(shown.size) { i ->
                        val l = shown[i]
                        val bg = when (l.kind) { DiffKind.ADD -> Color(0x3328A745); DiffKind.REMOVE -> Color(0x33D73A49); DiffKind.SAME -> Color.Transparent }
                        Text((when (l.kind) { DiffKind.ADD -> "+ "; DiffKind.REMOVE -> "− "; DiffKind.SAME -> "  " }) + l.text, fontFamily = FontFamily.Monospace, fontSize = 12.sp, modifier = Modifier.background(bg).padding(horizontal = 8.dp), softWrap = false)
                    }
                }
            }
        }
    }
}
