package app.omniagent.ai.agent

import app.omniagent.ai.data.CouncilJson
import app.omniagent.ai.data.CouncilResultJson
import app.omniagent.ai.data.db.AppDatabase
import app.omniagent.ai.data.db.GroupBudgetEntity
import app.omniagent.ai.data.db.GroupDiscussionEntity
import app.omniagent.ai.data.db.GroupExecutionEntity
import app.omniagent.ai.data.db.GroupMessageEntity
import app.omniagent.ai.data.db.GroupRoundEntity
import app.omniagent.ai.data.db.GroupTaskEntity
import app.omniagent.ai.data.db.GroupVoteEntity
import app.omniagent.ai.data.db.UsageEntity
import app.omniagent.ai.data.decodeFull
import app.omniagent.ai.data.encodeFull
import app.omniagent.ai.data.repo.ConnectorRepository
import app.omniagent.ai.data.repo.CouncilRepository
import app.omniagent.ai.data.repo.ProjectRepository
import app.omniagent.ai.data.toCore
import app.omniagent.ai.data.toEntity
import app.omniagent.core.council.BudgetSnapshot
import app.omniagent.core.council.CouncilConfig
import app.omniagent.core.council.CouncilEvent
import app.omniagent.core.council.CouncilOrchestrator
import app.omniagent.core.council.CouncilPreflight
import app.omniagent.core.council.CouncilRequest
import app.omniagent.core.council.MessageType
import app.omniagent.core.council.ModelUsage
import app.omniagent.core.council.ParticipantStatus
import app.omniagent.core.council.PendingApproval
import app.omniagent.core.council.ResearchItem
import app.omniagent.core.council.ResearchResultItem
import app.omniagent.core.http.HttpTransport
import app.omniagent.core.json.Jx
import app.omniagent.core.json.asArray
import app.omniagent.core.json.asObject
import app.omniagent.core.json.asString
import app.omniagent.core.provider.ProviderRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class MemberLive(val status: ParticipantStatus = ParticipantStatus.IDLE, val detail: String? = null, val chars: Int = 0)
data class ApprovalUi(val participantLabel: String, val summary: String)

/** Transient state shown while a council task runs. Everything lasting is in Room. */
data class CouncilLive(
    val taskId: String,
    val groupId: String,
    val running: Boolean = true,
    val paused: Boolean = false,
    val stageTitle: String = "Preparing",
    val round: Int = 0,
    val members: Map<String, MemberLive> = emptyMap(),
    val notices: List<String> = emptyList(),
    val budget: BudgetSnapshot? = null,
    val approval: ApprovalUi? = null,
)

/**
 * Runs council tasks in the application scope (so they continue while you navigate), saves every contribution, round,
 * vote, file operation and usage figure to Room as it happens, and routes deletion approvals to the UI.
 * Tasks stop when the app process is killed; a task left RUNNING is marked INTERRUPTED at next launch.
 */
class CouncilRunner(
    private val scope: CoroutineScope,
    private val db: AppDatabase,
    private val repo: CouncilRepository,
    private val projects: ProjectRepository,
    private val connectors: ConnectorRepository,
    private val registry: ProviderRegistry,
    private val http: HttpTransport,
) {
    private val _live = MutableStateFlow<Map<String, CouncilLive>>(emptyMap())
    val live: StateFlow<Map<String, CouncilLive>> = _live
    private val jobs = ConcurrentHashMap<String, Job>()
    private val orchestrators = ConcurrentHashMap<String, CouncilOrchestrator>()
    private val approvals = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()

    fun isRunning(taskId: String) = jobs[taskId]?.isActive == true

    private fun update(taskId: String, f: (CouncilLive) -> CouncilLive) {
        _live.value = _live.value.toMutableMap().also { m -> m[taskId]?.let { m[taskId] = f(it) } }
    }

    private fun addNotice(taskId: String, text: String) = update(taskId) { it.copy(notices = (it.notices + text).takeLast(40)) }

    /** Creates the task row and starts the run. Problems that prevent starting are saved on the task (status FAILED) and shown. */
    suspend fun start(groupId: String, prompt: String, projectId: String? = null, parentTaskId: String? = null): String {
        val taskId = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val group = repo.group(groupId)
        db.council().upsertTask(GroupTaskEntity(taskId, groupId, projectId ?: group?.projectId, prompt, "RUNNING", parentTaskId, startedAt = now))
        db.council().upsertDiscussion(GroupDiscussionEntity(taskId, taskId, groupId, prompt.take(80), now, now))
        _live.value = _live.value + (taskId to CouncilLive(taskId, groupId))
        jobs[taskId] = scope.launch { execute(taskId, groupId, prompt, projectId ?: group?.projectId, parentTaskId) }
        return taskId
    }

    fun pause(taskId: String) { orchestrators[taskId]?.pause() }
    fun resume(taskId: String) { orchestrators[taskId]?.resume() }
    fun stop(taskId: String) { jobs[taskId]?.cancel() }

    fun resolveApproval(taskId: String, approved: Boolean) {
        update(taskId) { it.copy(approval = null) }
        approvals.remove(taskId)?.complete(approved)
    }

    /** User message to the whole group or one member of a RUNNING task. Delivered at the start of the next stage. */
    suspend fun sendMessage(taskId: String, text: String, memberId: String?) {
        if (text.isBlank()) return
        db.council().insertMessage(GroupMessageEntity(taskId = taskId, text = text.trim(), targetMemberId = memberId, createdAt = System.currentTimeMillis()))
        orchestrators[taskId]?.postUserMessage(text, memberId)
    }

    /** Approve or reject (roll back) a file the council changed. Works while the app still holds the run in memory. */
    fun reviewFile(taskId: String, path: String, approve: Boolean): String {
        val files = orchestrators[taskId]?.files ?: return "This task is no longer in memory. Use Project > Files > version history to restore an older version."
        return if (approve) { files.approve(path); "Approved $path." } else files.reject(path)
    }

    fun fileStates(taskId: String): Map<String, String> = orchestrators[taskId]?.files?.records()?.associate { it.path to it.state.name } ?: emptyMap()

    /** One extra real call to a single member (Ask this model / Agree / Disagree / Expand). */
    fun ask(taskId: String, memberId: String, instruction: String, replyTo: List<String>) {
        if (isRunning(taskId)) { scope.launch { sendMessage(taskId, instruction, memberId) }; return }
        scope.launch {
            val task = db.council().task(taskId) ?: return@launch
            val participants = repo.participants(task.groupId)
            val history = db.council().contributions(taskId).map { it.toCore() }
            val research = loadResearch(taskId)
            val cfg = CouncilJson.decodeFull(task.configJson)
            val orch = CouncilOrchestrator(registry, http, connectors.searchFunction(), task.projectId?.let { projects.workspace(it) }, null)
            val req = CouncilRequest(taskId, task.groupId, task.prompt, participants, cfg, projectName = null)
            var seq = db.council().contributions(taskId).size
            orch.ask(req, memberId, instruction, history, research, replyTo).collect { ev ->
                when (ev) {
                    is CouncilEvent.ContributionAdded -> db.council().upsertContribution(ev.contribution.toEntity(++seq))
                    is CouncilEvent.ResearchAdded -> saveResearch(taskId, ev.item)
                    is CouncilEvent.Notice -> db.council().insertExecution(GroupExecutionEntity(taskId = taskId, kind = if (ev.warning) "WARNING" else "NOTICE", text = ev.text, createdAt = System.currentTimeMillis()))
                    is CouncilEvent.UsageUpdated -> recordUsage(taskId, participants, mutableMapOf(), ev)
                    else -> {}
                }
            }
        }
    }

    private suspend fun loadResearch(taskId: String): List<ResearchItem> = db.council().researchRows(taskId).mapNotNull { row ->
        val o = Jx.parseObject(row.dataJson) ?: return@mapNotNull null
        ResearchItem(o["id"].asString ?: return@mapNotNull null, o["query"].asString.orEmpty(), o["by"].asString.orEmpty(),
            o["results"].asArray.orEmpty().mapNotNull { e -> val r = e.asObject ?: return@mapNotNull null; ResearchResultItem(r["title"].asString.orEmpty(), r["url"].asString.orEmpty(), r["snippet"].asString.orEmpty()) },
            o["error"].asString, row.createdAt)
    }

    private suspend fun saveResearch(taskId: String, item: ResearchItem) {
        val data = Jx.obj("id" to item.id, "query" to item.query, "by" to item.requestedBy, "error" to item.error, "warnings" to item.injectionWarnings,
            "results" to item.results.map { mapOf("title" to it.title, "url" to it.url, "snippet" to it.snippet) }).toString()
        db.council().insertExecution(GroupExecutionEntity(taskId = taskId, kind = "RESEARCH", text = "${item.id}: ${item.query}", dataJson = data, createdAt = item.at))
    }

    private suspend fun recordUsage(taskId: String, participants: List<app.omniagent.core.council.Participant>, last: MutableMap<String, ModelUsage>, ev: CouncilEvent.UsageUpdated) {
        val p = participants.firstOrNull { it.id == ev.usage.participantId } ?: return
        val prev = last[p.id]
        val dIn = (ev.usage.promptTokens ?: 0) - (prev?.promptTokens ?: 0)
        val dOut = (ev.usage.completionTokens ?: 0) - (prev?.completionTokens ?: 0)
        val cost = ((ev.usage.reportedCostUsd ?: 0.0) + (ev.usage.estimatedCostUsd ?: 0.0)) - ((prev?.reportedCostUsd ?: 0.0) + (prev?.estimatedCostUsd ?: 0.0))
        val hasCost = ev.usage.reportedCostUsd != null || ev.usage.estimatedCostUsd != null
        last[p.id] = ev.usage
        db.usage().insert(UsageEntity(
            conversationId = null, providerId = p.provider.id, modelId = p.modelId,
            promptTokens = dIn.takeIf { ev.usage.promptTokens != null }, completionTokens = dOut.takeIf { ev.usage.completionTokens != null },
            totalTokens = if (ev.usage.promptTokens != null || ev.usage.completionTokens != null) dIn + dOut else null,
            costUsd = cost.takeIf { hasCost && it > 0.0 }, createdAt = System.currentTimeMillis(),
        ))
    }

    private suspend fun fail(taskId: String, message: String, status: String = "FAILED") {
        val t = db.council().task(taskId)
        if (t != null) db.council().upsertTask(t.copy(status = status, error = message, finishedAt = System.currentTimeMillis()))
        update(taskId) { it.copy(running = false, notices = (it.notices + message).takeLast(40)) }
    }

    private suspend fun execute(taskId: String, groupId: String, prompt: String, projectId: String?, parentTaskId: String?) {
        var finalStatus = "STOPPED"
        try {
            val group = repo.group(groupId) ?: run { fail(taskId, "This group no longer exists."); return }
            val members = repo.members(groupId)
            val participants = repo.participants(groupId)
            val cfg = CouncilJson.decode(group.configJson, group.mode, group.instructions, members.firstOrNull { it.isLead }?.id, members.firstOrNull { it.isModerator }?.id)
            val pre = CouncilPreflight.check(participants, cfg)
            if (!pre.canStart) {
                val hint = if (members.any { it.enabled && it.providerId.isBlank() }) " Some members have no model yet: open the group and choose a model for each role." else ""
                fail(taskId, pre.errors.joinToString(" ") + hint); return
            }

            val ws = projectId?.let { projects.workspace(it) }
            val project = projectId?.let { projects.project(it) }
            val previous = parentTaskId?.let { db.council().task(it)?.resultJson }?.let { CouncilResultJson.decode(it)?.agreedSolution }
            val notes = ArrayList<String>()
            val searchFn = connectors.searchFunction()
            notes.add(if (searchFn != null && cfg.allowSearch) "Web search: available through the orchestrator (results are cited as [R#])." else "Web search: not available in this task.")
            notes.add("GitHub and MCP tools are not available to council members; they can only suggest such actions.")
            if (ws == null) notes.add("No project is attached, so council members cannot create files.")

            val participantsJson = Jx.from(participants.map { mapOf("id" to it.id, "label" to it.label, "role" to it.role.name, "providerId" to it.provider.id, "modelId" to it.modelId, "enabled" to it.enabled) }).toString()
            val base = db.council().task(taskId)!!
            db.council().upsertTask(base.copy(participantsJson = participantsJson, configJson = CouncilJson.encodeFull(cfg)))
            update(taskId) { it.copy(members = participants.associate { p -> p.id to MemberLive(if (p.enabled) ParticipantStatus.IDLE else ParticipantStatus.SKIPPED, if (p.enabled) null else "not available") }) }

            val orch = CouncilOrchestrator(registry, http, searchFn, ws, approver = { req -> awaitApproval(taskId, req) })
            orchestrators[taskId] = orch
            val request = CouncilRequest(taskId, groupId, prompt, participants, cfg, previous, emptyList(), project?.name, notes)
            val lastUsage = HashMap<String, ModelUsage>()
            var seq = 0
            var finished = false
            orch.run(request).collect { ev ->
                val now = System.currentTimeMillis()
                when (ev) {
                    is CouncilEvent.Started -> ev.warnings.forEach { w -> db.council().insertExecution(GroupExecutionEntity(taskId = taskId, kind = "WARNING", text = w, createdAt = now)); addNotice(taskId, w) }
                    is CouncilEvent.StageStarted -> {
                        db.council().insertRound(GroupRoundEntity(taskId = taskId, stageIndex = ev.index, round = ev.round, kind = ev.kind.name, title = ev.title, participantIdsJson = CouncilJson.strings(ev.participantIds), startedAt = now))
                        db.council().insertExecution(GroupExecutionEntity(taskId = taskId, kind = "STAGE", text = (if (ev.round > 0) "Round ${ev.round}: " else "") + ev.title, createdAt = now))
                        update(taskId) { it.copy(stageTitle = ev.title, round = ev.round) }
                    }
                    is CouncilEvent.StatusChanged -> {
                        update(taskId) { it.copy(members = it.members + (ev.participantId to MemberLive(ev.status, ev.detail, if (ev.status == ParticipantStatus.RESPONDING) 0 else it.members[ev.participantId]?.chars ?: 0))) }
                        if (ev.status in setOf(ParticipantStatus.FAILED, ParticipantStatus.SKIPPED, ParticipantStatus.LIMIT_REACHED))
                            db.council().insertExecution(GroupExecutionEntity(taskId = taskId, kind = "STATUS", text = "${participants.firstOrNull { it.id == ev.participantId }?.label ?: ev.participantId}: ${ev.status.name.lowercase().replace('_', ' ')}${ev.detail?.let { " - $it" } ?: ""}", createdAt = now))
                    }
                    is CouncilEvent.Progress -> update(taskId) { it.copy(members = it.members + (ev.participantId to (it.members[ev.participantId] ?: MemberLive()).copy(chars = ev.chars))) }
                    is CouncilEvent.ContributionAdded -> {
                        db.council().upsertContribution(ev.contribution.toEntity(++seq))
                        ev.contribution.vote?.let { v -> db.council().insertVote(GroupVoteEntity(taskId = taskId, voterId = ev.contribution.participantId ?: "", voterLabel = ev.contribution.participantLabel, choice = v.choice, reason = v.reason, confidence = v.confidence, blocking = v.blocking, blockingReason = v.blockingReason)) }
                    }
                    is CouncilEvent.ResearchAdded -> saveResearch(taskId, ev.item)
                    is CouncilEvent.FileChanged -> db.council().insertExecution(GroupExecutionEntity(taskId = taskId, kind = "FILE", text = "${participants.firstOrNull { it.id == ev.result.participantId }?.label ?: "?"}: ${ev.result.op} ${ev.result.path} - ${if (ev.result.ok) "done" else "refused"}",
                        dataJson = Jx.obj("participant" to ev.result.participantId, "op" to ev.result.op, "path" to ev.result.path, "ok" to ev.result.ok, "message" to ev.result.message.take(500), "version" to ev.result.version, "conflict" to ev.result.conflict).toString(), createdAt = now))
                    is CouncilEvent.ConflictRaised -> db.council().insertExecution(GroupExecutionEntity(taskId = taskId, kind = "CONFLICT", text = "Conflict on ${ev.conflict.path}: ${ev.conflict.proposedBy} vs v${ev.conflict.currentVersion}",
                        dataJson = Jx.obj("path" to ev.conflict.path, "content" to ev.conflict.proposedContent).toString(), createdAt = now))
                    is CouncilEvent.UsageUpdated -> {
                        recordUsage(taskId, participants, lastUsage, ev)
                        db.council().upsertBudget(GroupBudgetEntity(taskId, CouncilJson.encodeBudget(ev.budget), CouncilJson.encodeUsage(lastUsage.values.toList()), now))
                        update(taskId) { it.copy(budget = ev.budget) }
                    }
                    is CouncilEvent.Notice -> { db.council().insertExecution(GroupExecutionEntity(taskId = taskId, kind = if (ev.warning) "WARNING" else "NOTICE", text = ev.text, createdAt = now)); addNotice(taskId, ev.text) }
                    CouncilEvent.Paused -> { db.council().insertExecution(GroupExecutionEntity(taskId = taskId, kind = "PAUSE", text = "Paused by you. Calls already in flight still finish.", createdAt = now)); update(taskId) { it.copy(paused = true) } }
                    CouncilEvent.Resumed -> { db.council().insertExecution(GroupExecutionEntity(taskId = taskId, kind = "RESUME", text = "Resumed.", createdAt = now)); update(taskId) { it.copy(paused = false) } }
                    is CouncilEvent.VotesTallied -> db.council().insertExecution(GroupExecutionEntity(taskId = taskId, kind = "VOTES", text = "Votes: " + ev.tally.counts.entries.joinToString { it.key + "=" + it.value } + if (ev.tally.blockedByConcern) " (blocking concern raised)" else "", createdAt = now))
                    is CouncilEvent.Finished -> {
                        finished = true
                        finalStatus = ev.result.status.name
                        val t = db.council().task(taskId)!!
                        db.council().upsertTask(t.copy(status = finalStatus, resultJson = CouncilResultJson.encode(ev.result), finishedAt = now, error = if (ev.result.status.name == "FAILED" || ev.result.status.name == "NO_PARTICIPANTS") ev.result.notes.firstOrNull() else null))
                        db.council().upsertBudget(GroupBudgetEntity(taskId, CouncilJson.encodeBudget(ev.result.budget), CouncilJson.encodeUsage(ev.result.usage), now))
                    }
                }
            }
            if (!finished) finalStatus = "FAILED"
        } catch (e: CancellationException) {
            finalStatus = "STOPPED"
            withContext(NonCancellable) {
                db.council().task(taskId)?.let { db.council().upsertTask(it.copy(status = "STOPPED", finishedAt = System.currentTimeMillis(), error = "Stopped by you. The contributions so far are kept; no final summary was written.")) }
            }
            throw e
        } catch (e: Exception) {
            finalStatus = "FAILED"
            withContext(NonCancellable) { fail(taskId, "The council task failed: ${e.message ?: e.javaClass.simpleName}") }
        } finally {
            withContext(NonCancellable) {
                approvals.remove(taskId)?.complete(false)
                jobs.remove(taskId)
                update(taskId) { it.copy(running = false, paused = false, approval = null) }
            }
        }
    }

    private suspend fun awaitApproval(taskId: String, req: PendingApproval): Boolean {
        val d = CompletableDeferred<Boolean>()
        approvals[taskId] = d
        update(taskId) { it.copy(approval = ApprovalUi(req.participantLabel, req.summary)) }
        return d.await()
    }

    fun clearLive(taskId: String) { if (!isRunning(taskId)) _live.value = _live.value - taskId }
}
