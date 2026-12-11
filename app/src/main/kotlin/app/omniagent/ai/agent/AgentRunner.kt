package app.omniagent.ai.agent

import app.omniagent.ai.data.db.AgentTaskEntity
import app.omniagent.ai.data.db.AppDatabase
import app.omniagent.ai.data.db.ToolRunEntity
import app.omniagent.ai.data.db.UsageEntity
import app.omniagent.ai.data.prefs.SettingsStore
import app.omniagent.ai.data.repo.ChatRepository
import app.omniagent.ai.data.repo.ConnectorRepository
import app.omniagent.ai.data.repo.ProjectRepository
import app.omniagent.ai.data.repo.ProviderRepository
import app.omniagent.ai.data.security.CredentialStore
import app.omniagent.ai.data.toJson
import app.omniagent.core.agent.AgentEngine
import app.omniagent.core.agent.AgentEvent
import app.omniagent.core.agent.AgentMode
import app.omniagent.core.agent.AgentRequest
import app.omniagent.core.agent.AgentRunConfig
import app.omniagent.core.agent.ApprovalDecision
import app.omniagent.core.agent.ApprovalRequest
import app.omniagent.core.agent.Approver
import app.omniagent.core.agent.EndReason
import app.omniagent.core.agent.PlanState
import app.omniagent.core.agent.PlanStep
import app.omniagent.core.agent.PromptContext
import app.omniagent.core.agent.Prompts
import app.omniagent.core.agent.ToolContext
import app.omniagent.core.agent.ToolMode
import app.omniagent.core.http.HttpTransport
import app.omniagent.core.provider.Role
import app.omniagent.core.security.Redactor
import app.omniagent.core.usage.Cost
import app.omniagent.core.usage.Pricing
import app.omniagent.core.workspace.ChangeKind
import app.omniagent.core.workspace.ProjectKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume

/** What the chat screen shows while (and just after) the agent works. */
data class RunUiState(
    val conversationId: String,
    val taskId: String,
    val running: Boolean = true,
    val streamingText: String = "",
    val streamingReasoning: String = "",
    val plan: List<PlanStep> = emptyList(),
    val pendingApproval: ApprovalRequest? = null,
    val activeTool: String? = null,
    val iteration: Int = 0,
    val maxIterations: Int = 0,
    val notice: String? = null,
)

/**
 * Runs agent tasks in the application scope so they continue while the user navigates, persists every step to Room,
 * and routes approvals to the UI. Tasks stop when the app process is killed (there is no background service);
 * a task left RUNNING is marked FAILED at next launch.
 */
class AgentRunner(
    private val scope: CoroutineScope,
    private val db: AppDatabase,
    private val chats: ChatRepository,
    private val projects: ProjectRepository,
    private val providers: ProviderRepository,
    private val connectors: ConnectorRepository,
    private val settingsStore: SettingsStore,
    private val permissions: AppPermissionStore,
    private val creds: CredentialStore,
    private val http: HttpTransport,
) {
    private val _states = MutableStateFlow<Map<String, RunUiState>>(emptyMap())
    val states: StateFlow<Map<String, RunUiState>> = _states

    private val jobs = ConcurrentHashMap<String, Job>()
    private val approvals = ConcurrentHashMap<String, kotlinx.coroutines.CancellableContinuation<ApprovalDecision>>()

    fun isRunning(conversationId: String) = jobs[conversationId]?.isActive == true

    private fun update(cid: String, f: (RunUiState) -> RunUiState) {
        _states.value = _states.value.toMutableMap().also { m -> m[cid]?.let { m[cid] = f(it) } }
    }

    fun cancel(cid: String) { jobs[cid]?.cancel() }

    fun resolveApproval(cid: String, callId: String, decision: ApprovalDecision) {
        update(cid) { it.copy(pendingApproval = null) }
        approvals.remove(callId)?.resume(decision)
    }

    /** Starts a run for the last user message of the conversation. No-op when one is already running. */
    fun start(cid: String) {
        if (isRunning(cid)) return
        val taskId = UUID.randomUUID().toString()
        _states.value = _states.value + (cid to RunUiState(cid, taskId))
        jobs[cid] = scope.launch { execute(cid, taskId) }
    }

    private suspend fun fail(cid: String, taskId: String, title: String, message: String) {
        chats.insertNotice(cid, message)
        db.tasks().upsertTask(AgentTaskEntity(taskId, cid, null, title, "FAILED", errorMessage = message, startedAt = System.currentTimeMillis(), finishedAt = System.currentTimeMillis()))
        _states.value = _states.value - cid
    }

    private suspend fun execute(cid: String, taskId: String) {
        val startedAt = System.currentTimeMillis()
        val conv = chats.conversation(cid)
        if (conv == null) { update(cid) { it.copy(running = false) }; return }
        val s = settingsStore.current()
        val providerEntity = (conv.providerId?.let { providers.provider(it) }) ?: providers.observeProviders().first().filter { it.enabled }.let { l -> l.firstOrNull { it.isDefault } ?: l.firstOrNull() }
        if (providerEntity == null) { fail(cid, taskId, conv.title, "No AI provider is set up yet. Open Settings > Providers and add one with your API key."); return }
        val modelId = conv.modelId ?: providerEntity.defaultModelId
        if (modelId.isNullOrBlank()) { fail(cid, taskId, conv.title, "No model is selected. Tap the model name above the message box and choose one."); return }
        val cfg = providers.config(providerEntity.id)
        if (cfg == null) { fail(cid, taskId, conv.title, "The provider could not be loaded."); return }
        if (cfg.apiKey.isBlank() && providerEntity.presetKey != "custom_openai") {
            fail(cid, taskId, conv.title, "No API key is stored for ${cfg.name}. Add it in Settings > Providers."); return
        }

        providers.markUsed(providerEntity.id, modelId)
        val project = conv.projectId?.let { projects.project(it) }
        val ws = project?.let { projects.workspace(it.id) }
        val history = chats.history(cid)
        val notes = connectors.connectorNotes().toMutableList()
        if (conv.agentMode && project == null) notes.add("No project is open in this chat, so file tools will fail. Tell the user to open or create a project if they want files.")
        val instructions = listOf(s.customInstructions, project?.instructions.orEmpty()).filter { it.isNotBlank() }.joinToString("\n\n")
        val system = Prompts.system(PromptContext(
            date = LocalDate.now().toString(), projectName = project?.name,
            projectKind = project?.let { runCatching { ProjectKind.valueOf(it.kind).label }.getOrNull() },
            projectTree = ws?.tree(), agentMode = conv.agentMode, connectorNotes = notes, userInstructions = instructions,
        ))
        val tools = if (conv.agentMode) connectors.tools() else emptyList()
        val plan = PlanState()
        val ctx = ToolContext(taskId, project?.id, ws, plan, log = {}, untrustedProjectContent = project?.importedContent == true)
        val secrets = listOfNotNull(cfg.apiKey, connectors.githubToken(), creds.get(CredentialStore.SEARCH_KEY))
        val redactor = Redactor(secrets)
        val approver = Approver { req -> awaitApproval(cid, req) }
        val engine = AgentEngine(providers.registry, http, permissions, approver, redactor)
        val runConfig = AgentRunConfig(maxIterations = s.maxIterations, toolTimeoutMs = s.toolTimeoutSec * 1000L)
        val request = AgentRequest(
            taskId = taskId, provider = cfg, model = modelId, history = history, systemPrompt = system, tools = tools, toolContext = ctx,
            mode = if (conv.agentMode) AgentMode.AGENT else AgentMode.CHAT,
            toolMode = runCatching { ToolMode.valueOf(s.toolMode) }.getOrDefault(ToolMode.AUTO),
            config = runConfig, temperature = s.temperature.toDoubleOrNull(), maxTokens = s.maxOutputTokens.takeIf { it > 0 },
            startTainted = history.any { it.role == Role.TOOL && it.text.contains("<untrusted_content") },
        )
        val title = conv.title
        db.tasks().upsertTask(AgentTaskEntity(taskId, cid, project?.id, title, "RUNNING", startedAt = startedAt))
        update(cid) { it.copy(maxIterations = runConfig.maxIterations) }

        val textBuf = StringBuilder()
        val reasonBuf = StringBuilder()
        var iterations = 0
        var status = "COMPLETED"
        var errorMessage: String? = null
        try {
            engine.run(request).collect { ev ->
                when (ev) {
                    is AgentEvent.IterationStarted -> { iterations = ev.index; update(cid) { it.copy(iteration = ev.index, maxIterations = ev.max) } }
                    is AgentEvent.TextDelta -> { textBuf.append(ev.text); update(cid) { it.copy(streamingText = textBuf.toString()) } }
                    is AgentEvent.ReasoningDelta -> { reasonBuf.append(ev.text); update(cid) { it.copy(streamingReasoning = reasonBuf.toString()) } }
                    is AgentEvent.Notice -> update(cid) { it.copy(notice = ev.text) }
                    is AgentEvent.AssistantTurn -> {
                        chats.insertAssistant(cid, ev.message.text, reasonBuf.toString(), if (ev.message.toolCalls.isEmpty()) null else ev.message.toolCalls.toJson(), modelId)
                        textBuf.clear(); reasonBuf.clear()
                        update(cid) { it.copy(streamingText = "", streamingReasoning = "") }
                    }
                    is AgentEvent.ToolRequested -> db.tasks().insertRun(ToolRunEntity(taskId = taskId, callId = ev.call.id, toolName = ev.call.name, title = ev.title, risk = ev.risk.name, summary = redactor.redact(ev.summary), outcome = "PENDING", createdAt = System.currentTimeMillis()))
                    is AgentEvent.ToolStarted -> update(cid) { it.copy(activeTool = ev.name) }
                    is AgentEvent.ToolFinished -> {
                        db.tasks().run(taskId, ev.callId)?.let { db.tasks().updateRun(it.copy(outcome = ev.outcome.name, resultPreview = redactor.redact(ev.result.content).take(800), durationMs = ev.durationMs)) }
                        update(cid) { it.copy(activeTool = null) }
                        project?.let { p -> ev.result.artifactPaths.forEach { projects.addArtifact(p.id, cid, it) } }
                    }
                    is AgentEvent.ToolMessageAdded -> chats.insertTool(cid, ev.message.toolCallId, ev.message.toolName, ev.message.text, ev.message.isError)
                    is AgentEvent.PlanChanged -> { update(cid) { it.copy(plan = ev.steps) } }
                    is AgentEvent.FilesChanged -> project?.let { p -> ev.changes.filter { it.kind != ChangeKind.DELETED }.map { it.path }.filter { it.substringAfterLast('.', "").lowercase() in ARTIFACT_EXT }.forEach { projects.addArtifact(p.id, cid, it) } }
                    is AgentEvent.UsageReported -> {
                        val m = providers.model(providerEntity.id, modelId)
                        val pricing = if (m?.promptPricePerMTok != null && m.completionPricePerMTok != null) Pricing(m.promptPricePerMTok, m.completionPricePerMTok) else null
                        db.usage().insert(UsageEntity(conversationId = cid, providerId = providerEntity.id, modelId = modelId, promptTokens = ev.usage.promptTokens, completionTokens = ev.usage.completionTokens, totalTokens = ev.usage.totalTokens, costUsd = Cost.estimate(ev.usage, pricing), createdAt = System.currentTimeMillis()))
                    }
                    is AgentEvent.Finished -> {
                        when {
                            ev.error != null -> { status = "FAILED"; errorMessage = ev.error!!.userMessage + " " + ev.error!!.advice }
                            ev.reason == EndReason.MAX_ITERATIONS -> { status = "MAX_ITERATIONS"; errorMessage = "Stopped after ${runConfig.maxIterations} steps. Send \"continue\" to let the agent keep going." }
                            ev.reason == EndReason.ERROR -> { status = "FAILED"; errorMessage = ev.message ?: "The task failed." }
                        }
                    }
                    else -> Unit
                }
            }
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                if (textBuf.isNotBlank()) chats.insertAssistant(cid, textBuf.toString() + "\n\n_(stopped)_", null, null, modelId)
                else chats.insertNotice(cid, "Stopped.")
                db.tasks().upsertTask(AgentTaskEntity(taskId, cid, project?.id, title, "CANCELLED", iterations, null, null, startedAt, System.currentTimeMillis()))
                update(cid) { it.copy(running = false, pendingApproval = null, streamingText = "", activeTool = null) }
                _states.value = _states.value - cid
            }
            throw e
        } catch (e: Exception) {
            status = "FAILED"; errorMessage = redactor.redact(e.message ?: e.javaClass.simpleName)
        }
        withContext(NonCancellable) {
            if (errorMessage != null) chats.insertNotice(cid, errorMessage!!)
            db.tasks().upsertTask(AgentTaskEntity(taskId, cid, project?.id, title, status, iterations, errorMessage, null, startedAt, System.currentTimeMillis()))
            _states.value = _states.value - cid
        }
    }

    private suspend fun awaitApproval(cid: String, req: ApprovalRequest): ApprovalDecision = suspendCancellableCoroutine { cont ->
        approvals[req.callId] = cont
        update(cid) { it.copy(pendingApproval = req) }
        cont.invokeOnCancellation { approvals.remove(req.callId); update(cid) { s -> s.copy(pendingApproval = null) } }
    }

    companion object {
        private val ARTIFACT_EXT = setOf("html", "htm", "md", "markdown", "svg", "png", "jpg", "jpeg", "webp")
    }
}
