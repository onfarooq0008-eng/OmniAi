@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.omniagent.ai.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.omniagent.ai.AppContainer
import app.omniagent.ai.agent.CouncilLive
import app.omniagent.ai.data.CouncilJson
import app.omniagent.ai.data.CouncilResultJson
import app.omniagent.ai.data.db.GroupExecutionEntity
import app.omniagent.ai.data.db.GroupTaskEntity
import app.omniagent.ai.data.toCore
import app.omniagent.ai.ui.components.AppTopBar
import app.omniagent.ai.ui.components.Chip
import app.omniagent.ai.ui.components.InfoCard
import app.omniagent.ai.ui.components.MarkdownView
import app.omniagent.ai.ui.components.SectionTitle
import app.omniagent.ai.ui.containerViewModel
import app.omniagent.core.council.Contribution
import app.omniagent.core.council.CouncilResult
import app.omniagent.core.council.MessageType
import app.omniagent.core.council.ParticipantStatus
import app.omniagent.core.json.Jx
import app.omniagent.core.json.asArray
import app.omniagent.core.json.asBool
import app.omniagent.core.json.asObject
import app.omniagent.core.json.asString
import app.omniagent.core.workspace.DiffKind
import app.omniagent.core.workspace.LineDiff
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class CouncilTaskVm(val c: AppContainer, val taskId: String) : ViewModel() {
    val task = c.db.council().observeTask(taskId)
    val contributions = c.db.council().observeContributions(taskId).map { l -> l.map { it.toCore() } }
    val executions = c.db.council().observeExecutions(taskId)
    val budget = c.db.council().observeBudget(taskId)
    val live = c.councilRunner.live
    var note by mutableStateOf<String?>(null)
    var fileStates by mutableStateOf<Map<String, String>>(emptyMap())

    fun refreshStates() { fileStates = c.councilRunner.fileStates(taskId) }
    fun pause() = c.councilRunner.pause(taskId)
    fun resume() = c.councilRunner.resume(taskId)
    fun stop() = c.councilRunner.stop(taskId)
    fun approval(ok: Boolean) = c.councilRunner.resolveApproval(taskId, ok)
    fun send(text: String, memberId: String?) = viewModelScope.launch { c.councilRunner.sendMessage(taskId, text, memberId) }
    fun ask(memberId: String, instruction: String, replyTo: List<String>) { c.councilRunner.ask(taskId, memberId, instruction, replyTo); note = "Sent to the model. Its answer appears in the discussion." }
    fun review(path: String, approve: Boolean) { note = c.councilRunner.reviewFile(taskId, path, approve); refreshStates() }
    fun improve(prompt: String, groupId: String, onStarted: (String) -> Unit) = viewModelScope.launch { onStarted(c.councilRunner.start(groupId, prompt, null, taskId)) }
}

private val TABS = listOf("Discussion", "Task Plan", "Research", "Project Files", "Activity", "Final Result")

private fun typeLabel(t: String) = runCatching { MessageType.valueOf(t).label }.getOrDefault(t)

@Composable
fun CouncilTaskScreen(taskId: String, onBack: () -> Unit, onOpenTask: (String) -> Unit) {
    val vm = containerViewModel(key = "ctask-$taskId") { CouncilTaskVm(it, taskId) }
    val task by vm.task.collectAsState(initial = null)
    val msgs by vm.contributions.collectAsState(initial = emptyList())
    val execs by vm.executions.collectAsState(initial = emptyList())
    val liveMap by vm.live.collectAsState()
    val live = liveMap[taskId]
    val t = task
    var tab by remember { mutableStateOf(0) }
    val running = live?.running == true && t?.status == "RUNNING"
    LaunchedEffect(msgs.size, execs.size) { vm.refreshStates() }

    Scaffold(topBar = { AppTopBar("Council task", onBack) }) { pad ->
        if (t == null) return@Scaffold
        Column(Modifier.padding(pad).fillMaxSize()) {
            Header(t, live, running, vm)
            ScrollableTabRow(selectedTabIndex = tab, edgePadding = 8.dp) { TABS.forEachIndexed { i, n -> Tab(selected = tab == i, onClick = { tab = i }, text = { Text(n) }) } }
            vm.note?.let { InfoCard("Note", it, Modifier.padding(8.dp)) }
            Column(Modifier.weight(1f)) {
                when (tab) {
                    0 -> DiscussionTab(vm, t, msgs, running, live)
                    1 -> PlanTab(t, execs)
                    2 -> ResearchTab(execs)
                    3 -> FilesTab(vm, t, execs, running)
                    4 -> ActivityTab(vm, execs, live)
                    else -> ResultTab(vm, t, msgs, onOpenTask)
                }
            }
        }
    }
    live?.approval?.let { a ->
        AlertDialog(onDismissRequest = {}, title = { Text("Approval needed") },
            text = { Text("${a.participantLabel} wants to: ${a.summary}\n\nNothing happens unless you allow it.") },
            confirmButton = { TextButton(onClick = { vm.approval(true) }) { Text("Allow") } },
            dismissButton = { TextButton(onClick = { vm.approval(false) }) { Text("Deny") } })
    }
}

@Composable
private fun Header(t: GroupTaskEntity, live: CouncilLive?, running: Boolean, vm: CouncilTaskVm) {
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(t.prompt, maxLines = 3, style = MaterialTheme.typography.bodyMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Chip(if (running && live?.paused == true) "paused" else t.status.lowercase().replace('_', ' '))
            if (running) Text("${live?.stageTitle.orEmpty()}${if ((live?.round ?: 0) > 0) " · round ${live?.round}" else ""}", style = MaterialTheme.typography.bodySmall)
        }
        if (running) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (live?.paused == true) Button(onClick = { vm.resume() }) { Text("Resume") } else OutlinedButton(onClick = { vm.pause() }) { Text("Pause Discussion") }
                OutlinedButton(onClick = { vm.stop() }) { Text("Stop Task", color = MaterialTheme.colorScheme.error) }
            }
            live?.let { l -> FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) { l.members.forEach { (id, m) -> Chip("${id.take(8)} ${m.status.name.lowercase()}${if (m.status == ParticipantStatus.RESPONDING) " ${m.chars}c" else ""}") } } }
        }
        live?.budget?.let { b -> Text("Used: ${b.reportedTokens} reported tokens · ${b.requests} calls · ${b.toolCalls} tool calls" + (b.reportedCostUsd?.let { " · reported cost $%.4f".format(it) } ?: " · cost unknown unless the provider reports it"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        t.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
    }
}

@Composable
private fun DiscussionTab(vm: CouncilTaskVm, t: GroupTaskEntity, msgs: List<Contribution>, running: Boolean, live: CouncilLive?) {
    val state = rememberLazyListState()
    var detail by remember { mutableStateOf<Contribution?>(null) }
    var compare by remember { mutableStateOf<Pair<Contribution, Contribution>?>(null) }
    var target by remember { mutableStateOf<String?>(null) }
    var text by remember { mutableStateOf("") }
    val members = remember(t.participantsJson) { participantList(t.participantsJson) }
    LaunchedEffect(msgs.size) { if (msgs.isNotEmpty()) state.animateScrollToItem(msgs.size - 1) }
    Column(Modifier.fillMaxSize()) {
        if (msgs.isEmpty()) Text(if (running) "Waiting for the first answers…" else "No messages.", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        LazyColumn(Modifier.weight(1f), state = state, contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(msgs, key = { it.id }) { m ->
                MessageCard(m, running, onAgree = { m.participantId?.let { vm.send("I agree with ${m.participantLabel}'s message ${m.id}. Build on it.", null) } },
                    onDisagree = { vm.send("I disagree with ${m.participantLabel}'s message ${m.id}. Please challenge it.", null) },
                    onExpand = { m.participantId?.let { id -> vm.ask(id, "Please expand on your earlier message ${m.id} with more detail.", listOf(m.id)) } },
                    onAsk = { m.participantId?.let { target = it } },
                    onCompare = { val other = msgs.lastOrNull { it.participantId != m.participantId && it.round == m.round && it.id != m.id }; if (other != null) compare = m to other else vm.note = "No other model's message in this round to compare with." },
                    onView = { detail = m })
            }
        }
        Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), label = { Text(if (target == null) "Message the whole group" else "Message ${members[target] ?: "one model"}") }, maxLines = 3)
                if (target != null) TextButton(onClick = { target = null }) { Text("Send to everyone instead") }
            }
            TextButton(enabled = text.isNotBlank(), onClick = { val tg = target; if (running) vm.send(text, tg) else if (tg != null) vm.ask(tg, text, emptyList()) else vm.note = "The task has finished. Use Final Result › Ask the group to improve, or tap Ask this model on a message."; text = "" }) { Text("Send") }
        }
        if (!running) Text("Finished. Agree and Disagree only work while the group is running; Ask and Expand make one extra real call to that model.", Modifier.padding(horizontal = 12.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    detail?.let { m -> ContributionDialog(m) { detail = null } }
    compare?.let { (a, b) -> AlertDialog(onDismissRequest = { compare = null }, title = { Text("${a.participantLabel} vs ${b.participantLabel}") },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) { LineDiff.diff(b.text, a.text).forEach { l ->
            Text((when (l.kind) { DiffKind.ADD -> "+ "; DiffKind.REMOVE -> "- "; else -> "  " }) + l.text, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall,
                color = when (l.kind) { DiffKind.ADD -> MaterialTheme.colorScheme.primary; DiffKind.REMOVE -> MaterialTheme.colorScheme.error; else -> MaterialTheme.colorScheme.onSurface }) } } },
        confirmButton = { TextButton(onClick = { compare = null }) { Text("Close") } })
    }
}

private fun participantList(json: String): Map<String, String> = (Jx.parseOrNull(json) as? kotlinx.serialization.json.JsonArray)?.mapNotNull { e ->
    val o = e as? kotlinx.serialization.json.JsonObject ?: return@mapNotNull null
    val id = (o["id"] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: return@mapNotNull null
    id to ((o["label"] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: id)
}?.toMap().orEmpty()

@Composable
private fun MessageCard(m: Contribution, running: Boolean, onAgree: () -> Unit, onDisagree: () -> Unit, onExpand: () -> Unit, onAsk: () -> Unit, onCompare: () -> Unit, onView: () -> Unit) {
    val isUser = m.type == MessageType.USER_MESSAGE
    var expanded by remember { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = if (isUser) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(m.participantLabel + (if (m.roleName.isNotBlank()) " · ${m.roleName}" else ""), style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Chip(m.type.label); if (m.round > 0) Chip("round ${m.round}"); Chip(if (m.structured || isUser) "ok" else "unstructured reply")
                if (m.duplicate) Chip("repeats an earlier point"); if (m.truncated) Chip("cut off")
            }
            if (!m.structured && !isUser) Text("This model did not follow the reply format. The text is shown as written and was not acted on.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            MarkdownView(if (expanded || m.text.length < 900) m.text else m.text.take(900) + "…", Modifier.fillMaxWidth())
            if (m.text.length >= 900) TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "Show less" else "Show more") }
            if (m.invalidCitations.isNotEmpty()) Text("Cites research that does not exist: ${m.invalidCitations.joinToString()}", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            if (m.files.isNotEmpty()) Text("Files: ${m.files.joinToString()}", style = MaterialTheme.typography.bodySmall)
            if (!isUser && m.type != MessageType.SYSTEM_NOTE) FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (running) { AssistChip(onClick = onAgree, label = { Text("Agree") }); AssistChip(onClick = onDisagree, label = { Text("Disagree") }) }
                if (m.participantId != null) { AssistChip(onClick = onExpand, label = { Text("Expand") }); AssistChip(onClick = onAsk, label = { Text("Ask this model") }) }
                AssistChip(onClick = onCompare, label = { Text("Compare") }); AssistChip(onClick = onView, label = { Text("View contribution") })
            }
        }
    }
}

@Composable
private fun ContributionDialog(m: Contribution, onDismiss: () -> Unit) {
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Contribution ${m.id}") },
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("From: ${m.participantLabel} (${m.roleName})\nType: ${m.type.label} · round ${m.round} · stage ${m.stage?.name?.lowercase() ?: "-"}")
            Text("Tokens: in ${m.usage?.promptTokens ?: "not reported"}, out ${m.usage?.completionTokens ?: "not reported"} · latency ${m.latencyMs?.let { "${it} ms" } ?: "-"} · cost ${m.usage?.costUsd?.let { "$%.5f".format(it) } ?: "not reported"}")
            if (m.replyTo.isNotEmpty()) Text("Replies to: ${m.replyTo.joinToString()}")
            if (m.citations.isNotEmpty()) Text("Cites: ${m.citations.joinToString()} (the model's citations are not independently verified)")
            if (m.files.isNotEmpty()) Text("Files: ${m.files.joinToString()}")
            if (m.toolOps.isNotEmpty()) Text("Requested operations (run by the orchestrator, not the model):\n" + m.toolOps.joinToString("\n"))
            if (m.openIssues.isNotEmpty()) Text("Open issues:\n" + m.openIssues.joinToString("\n") { "• $it" })
            m.position?.let { Text("Position: $it") }
            MarkdownView(m.text, Modifier.fillMaxWidth())
        } },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } })
}

@Composable
private fun PlanTab(t: GroupTaskEntity, execs: List<GroupExecutionEntity>) {
    val stages = execs.filter { it.kind == "STAGE" }
    LazyColumn(contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item { SectionTitle("Stages started so far") }
        if (stages.isEmpty()) item { Text("No stage has started yet.") }
        items(stages, key = { it.id }) { Text("${stages.indexOf(it) + 1}. ${it.text}") }
        item { Text("The plan comes from the group's mode. Optional review or debate stages are skipped when the group has nothing left to settle, so the number of rounds can be lower than the maximum.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        val r = CouncilResultJson.decode(t.resultJson)
        if (r != null && r.plan.isNotEmpty()) { item { SectionTitle("Plan from the final synthesis") }; items(r.plan) { Text("• $it") } }
    }
}

@Composable
private fun ResearchTab(execs: List<GroupExecutionEntity>) {
    val rows = execs.filter { it.kind == "RESEARCH" }
    LazyColumn(contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { InfoCard("How research works", "Only the app runs searches, and only when a model asks. Results get an id like [R1] and keep their source URL. Models may cite these ids; they cannot search on their own. What a model concludes from a source is its opinion, not a verified fact.") }
        if (rows.isEmpty()) item { Text("No searches yet, or web search is not set up. Connect a search provider under Connectors.") }
        items(rows, key = { it.id }) { r ->
            val o = Jx.parseObject(r.dataJson)
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(r.text, style = MaterialTheme.typography.titleSmall)
                    o?.get("error")?.asString?.takeIf { it.isNotBlank() }?.let { Text("Search failed: $it", color = MaterialTheme.colorScheme.error) }
                    o?.get("results")?.asArray?.forEach { e -> val x = e.asObject ?: return@forEach
                        Text(x["title"].asString.orEmpty(), style = MaterialTheme.typography.bodyMedium); Text(x["url"].asString.orEmpty(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary); Text(x["snippet"].asString.orEmpty().take(220), style = MaterialTheme.typography.bodySmall) }
                    if (o?.get("warnings")?.asArray?.isNotEmpty() == true) Text("Some text in these results looked like instructions to the AI and was treated as plain data.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
private fun FilesTab(vm: CouncilTaskVm, t: GroupTaskEntity, execs: List<GroupExecutionEntity>, running: Boolean) {
    val files = execs.filter { it.kind == "FILE" || it.kind == "CONFLICT" }
    LazyColumn(contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (t.projectId == null) item { InfoCard("No project", "This task has no project, so the group cannot read or write files. Choose a project in the group settings.") }
        item { Text("Models never write files directly. They ask, the app checks the path, the role permission and the file version, and nothing is silently overwritten. A newer change by someone else becomes a conflict, shown below, and is not applied.", style = MaterialTheme.typography.bodySmall) }
        if (files.isEmpty()) item { Text("No file activity.") }
        items(files, key = { it.id }) { f ->
            val o = Jx.parseObject(f.dataJson); val path = o?.get("path")?.asString
            Card(colors = CardDefaults.cardColors(containerColor = if (f.kind == "CONFLICT") MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainer)) {
                Column(Modifier.padding(12.dp)) {
                    Text(f.text, style = MaterialTheme.typography.bodyMedium)
                    o?.get("message")?.asString?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    val st = path?.let { vm.fileStates[it] }
                    if (st != null) Chip(st.lowercase())
                    if (path != null && f.kind == "FILE" && o?.get("ok")?.asBool == true && st == "PENDING") Row { TextButton(onClick = { vm.review(path, true) }) { Text("Approve") }; TextButton(onClick = { vm.review(path, false) }) { Text("Roll back") } }
                    if (f.kind == "CONFLICT") Text("The proposed content was kept for your decision and not applied.", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        if (!running) item { Text("Approve and Roll back need the task to still be in memory. Afterwards use the project's file history.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

@Composable
private fun ActivityTab(vm: CouncilTaskVm, execs: List<GroupExecutionEntity>, live: CouncilLive?) {
    val budget by vm.budget.collectAsState(initial = null)
    val usage = CouncilJson.decodeUsage(budget?.usageJson)
    LazyColumn(contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        item { SectionTitle("Per-model usage") }
        if (usage.isEmpty()) item { Text("No usage recorded yet.") }
        items(usage) { u -> Text("${u.participantId.take(8)}: ${u.requests} calls, tokens in ${u.promptTokens ?: "n/a"} / out ${u.completionTokens ?: "n/a"}, cost ${u.reportedCostUsd?.let { "$%.4f reported".format(it) } ?: u.estimatedCostUsd?.let { "$%.4f estimated from your price".format(it) } ?: "unknown"}, errors ${u.errors}", style = MaterialTheme.typography.bodySmall) }
        item { SectionTitle("Log") }
        items(execs.asReversed().take(200), key = { it.id }) { Text("${it.kind.lowercase()}: ${it.text}", style = MaterialTheme.typography.bodySmall) }
    }
}

@Composable
private fun ResultTab(vm: CouncilTaskVm, t: GroupTaskEntity, msgs: List<Contribution>, onOpenTask: (String) -> Unit) {
    val r: CouncilResult? = CouncilResultJson.decode(t.resultJson)
    var improve by remember { mutableStateOf(false) }
    var goal by remember { mutableStateOf("") }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (r == null) { Text(if (t.status == "RUNNING") "The final result appears when the group finishes." else "No final result was produced. ${t.error.orEmpty()}"); return@Column }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Chip(if (r.consensusReached) "consensus reached" else "no full consensus"); Chip(r.status.name.lowercase().replace('_', ' ')) }
        if (r.agreementSummary.isNotBlank()) Text(r.agreementSummary, style = MaterialTheme.typography.bodyMedium)
        Sec("Agreed solution") { MarkdownView(r.agreedSolution, Modifier.fillMaxWidth()) }
        ListSec("Decisions", r.decisions); ListSec("Alternatives considered", r.alternatives)
        ListSec("Remaining disagreements", r.remainingDisagreements); ListSec("Risks", r.risks); ListSec("Plan", r.plan)
        ListSec("Proposed actions (NOT executed, they need you)", r.proposedActions)
        r.votes?.let { v -> Sec("Votes") { Text(v.counts.entries.joinToString { "${it.key}: ${it.value}" } + if (v.blockedByConcern) "\nA blocking concern was raised, so a majority did not decide this." else ""); v.records.forEach { Text("• ${it.voterLabel}: ${it.vote.choice} — ${it.vote.reason}", style = MaterialTheme.typography.bodySmall) } } }
        if (r.unresolvedConflicts.isNotEmpty()) Sec("Unresolved file conflicts") { r.unresolvedConflicts.forEach { Text("• ${it.path} (proposed by ${it.proposedBy}, base v${it.baseVersion ?: "-"}, current v${it.currentVersion})") } }
        ListSec("Files changed", r.filesChanged); ListSec("Notes", r.notes)
        Text("Tokens: ${r.budget.reportedTokens} reported · calls: ${r.budget.requests} · duration ${r.budget.elapsedMs / 1000}s" + (r.budget.reportedCostUsd?.let { " · reported cost $%.4f".format(it) } ?: " · cost not reported"), style = MaterialTheme.typography.bodySmall)
        r.synthesizedBy?.let { Text("Written by $it. The consensus flag is computed by the app from votes and open objections, not claimed by the model.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        Button(onClick = { improve = true }) { Text("Ask the group to improve this") }
    }
    if (improve) AlertDialog(onDismissRequest = { improve = false }, title = { Text("What should improve?") },
        text = { OutlinedTextField(goal, { goal = it }, minLines = 3) },
        confirmButton = { TextButton(enabled = goal.isNotBlank(), onClick = { improve = false; vm.improve(goal.trim(), t.groupId, onOpenTask) }) { Text("Start") } },
        dismissButton = { TextButton(onClick = { improve = false }) { Text("Cancel") } })
}

@Composable private fun Sec(title: String, body: @Composable () -> Unit) { SectionTitle(title); body() }
@Composable private fun ListSec(title: String, items: List<String>) { if (items.isNotEmpty()) Sec(title) { items.forEach { Text("• $it") } } }
