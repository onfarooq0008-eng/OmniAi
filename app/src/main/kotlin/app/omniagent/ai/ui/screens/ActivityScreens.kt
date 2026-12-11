@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.omniagent.ai.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.History
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.omniagent.ai.AppContainer
import app.omniagent.ai.data.db.AgentTaskEntity
import app.omniagent.ai.data.db.UsageByModel
import app.omniagent.ai.data.db.UsageTotals
import app.omniagent.ai.ui.components.AppTopBar
import app.omniagent.ai.ui.components.Chip
import app.omniagent.ai.ui.components.EmptyState
import app.omniagent.ai.ui.components.InfoCard
import app.omniagent.ai.ui.components.LabeledRow
import app.omniagent.ai.ui.containerViewModel
import app.omniagent.ai.ui.formatTime
import app.omniagent.core.usage.Cost
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.stateIn

class ActivityVm(c: AppContainer) : ViewModel() {
    val tasks: StateFlow<List<AgentTaskEntity>> = c.db.tasks().observeTasks().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val container = c
}

@Composable
fun ActivityScreen(onBack: () -> Unit) {
    val vm = containerViewModel { ActivityVm(it) }
    val tasks by vm.tasks.collectAsState()
    Scaffold(topBar = { AppTopBar("Agent activity", onBack) }) { pad ->
        if (tasks.isEmpty()) EmptyState(Icons.Filled.History, "No activity yet", "Every agent task and every tool it used is listed here, with the outcome the tool really returned.", Modifier.padding(pad))
        else LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) { items(tasks, key = { it.id }) { TaskCard(vm.container, it) } }
    }
}

/** One agent task with its tool calls (expandable). This is also the safe "terminal": a read-only log, never a shell. */
@Composable
fun TaskCard(c: AppContainer, t: AgentTaskEntity) {
    var open by remember { mutableStateOf(false) }
    val runs by (if (open) c.db.tasks().observeRuns(t.id) else emptyFlow()).collectAsState(initial = emptyList())
    Card(Modifier.fillMaxWidth().clickable { open = !open }, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(t.title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 1)
                Chip(t.status, color = when (t.status) { "COMPLETED" -> MaterialTheme.colorScheme.secondaryContainer; "FAILED" -> MaterialTheme.colorScheme.errorContainer; else -> MaterialTheme.colorScheme.surfaceContainerHighest })
            }
            Text(formatTime(t.startedAt) + (t.finishedAt?.let { " · ${(it - t.startedAt) / 1000}s" } ?: "") + " · ${t.iterations} steps", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            t.errorMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            if (open) {
                if (runs.isEmpty()) Text("No tools were used.", style = MaterialTheme.typography.bodySmall)
                runs.forEach { r ->
                    Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { Text(r.title, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge); Chip(r.outcome) }
                        Text(r.summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (r.resultPreview.isNotBlank()) Text(r.resultPreview.take(500), fontFamily = FontFamily.Monospace, fontSize = 11.sp, maxLines = 8)
                    }
                }
            }
        }
    }
}

class UsageVm(c: AppContainer) : ViewModel() {
    var days by mutableStateOf(30)
    private val since get() = System.currentTimeMillis() - days * 86_400_000L
    private val containerTotals = c.db.usage()
    fun totalsFlow() = containerTotals.observeTotals(since)
    fun byModelFlow() = containerTotals.observeByModel(since)
}

@Composable
fun UsageScreen(onBack: () -> Unit) {
    val vm = containerViewModel { UsageVm(it) }
    val totals by remember(vm.days) { vm.totalsFlow() }.collectAsState(initial = UsageTotals(null, null, null, null, 0))
    val models by remember(vm.days) { vm.byModelFlow() }.collectAsState(initial = emptyList<UsageByModel>())
    Scaffold(topBar = { AppTopBar("Usage", onBack) }) { pad ->
        Column(Modifier.padding(pad).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { listOf(7, 30, 365).forEach { d -> FilterChip(selected = vm.days == d, onClick = { vm.days = d }, label = { Text(if (d == 365) "1 year" else "$d days") }) } }
            InfoCard("Totals", "Only numbers the provider reported are counted. Missing values mean the provider did not send them, not zero.") {
                LabeledRow("Requests", totals.requests.toString())
                LabeledRow("Input tokens", totals.promptTokens?.toString() ?: "Unknown")
                LabeledRow("Output tokens", totals.completionTokens?.toString() ?: "Unknown")
                LabeledRow("Cost", Cost.format(totals.costUsd))
            }
            Text("By model", style = MaterialTheme.typography.titleMedium)
            if (models.isEmpty()) Text("No usage recorded yet.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(models, key = { it.providerId + it.modelId }) { m ->
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                        Column(Modifier.padding(12.dp).fillMaxWidth()) {
                            Text(m.modelId, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                            Text("${m.requests} requests · in ${m.promptTokens ?: "?"} · out ${m.completionTokens ?: "?"} · ${Cost.format(m.costUsd)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}
