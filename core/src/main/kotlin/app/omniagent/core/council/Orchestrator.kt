package app.omniagent.core.council

import app.omniagent.core.http.HttpTransport
import app.omniagent.core.provider.ChatMessage
import app.omniagent.core.provider.ChatRequest
import app.omniagent.core.provider.ErrorKind
import app.omniagent.core.provider.ErrorMapper
import app.omniagent.core.provider.FinishReason
import app.omniagent.core.provider.ProviderException
import app.omniagent.core.provider.ProviderRegistry
import app.omniagent.core.provider.StreamEvent
import app.omniagent.core.provider.TokenUsage
import app.omniagent.core.provider.streamWithRetry
import app.omniagent.core.security.Redactor
import app.omniagent.core.usage.Cost
import app.omniagent.core.web.SearchResult
import app.omniagent.core.workspace.Workspace
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Runs one council task. Every participant is a real call through its own provider connection. Models never get tools
 * of their own: they answer in a validated JSON protocol and the orchestrator decides what (if anything) happens.
 * One orchestrator instance runs one task at a time.
 */
class CouncilOrchestrator(
    private val registry: ProviderRegistry,
    private val http: HttpTransport,
    private val search: (suspend (query: String, count: Int) -> List<SearchResult>)? = null,
    private val workspace: Workspace? = null,
    private val approver: (suspend (PendingApproval) -> Boolean)? = null,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val paused = MutableStateFlow(false)
    private val pauseAnnounced = AtomicBoolean(false)
    private val userQueue = ConcurrentLinkedQueue<Pair<String, String?>>()

    @Volatile var files: CouncilFiles? = null
        private set

    fun pause() { paused.value = true }
    fun resume() { paused.value = false }
    val isPaused: Boolean get() = paused.value

    /** A message from the user to the whole group (targetId = null) or to one member. Delivered at the next stage. */
    fun postUserMessage(text: String, targetId: String? = null) { if (text.isNotBlank()) userQueue.add(text.trim() to targetId) }

    fun run(req: CouncilRequest): Flow<CouncilEvent> = channelFlow { Session(req, this, emptyList(), emptyList()).execute() }

    /**
     * One extra call to a single member about the existing discussion ("Ask this model", agree / disagree / expand).
     * It is a real request, counted in usage, and stored like any other contribution.
     */
    fun ask(req: CouncilRequest, participantId: String, instruction: String, history: List<Contribution>, research: List<ResearchItem>, replyTo: List<String> = emptyList()): Flow<CouncilEvent> =
        channelFlow { Session(req, this, history, research).direct(participantId, instruction, replyTo) }

    private inner class Session(val req: CouncilRequest, val out: ProducerScope<CouncilEvent>, val history: List<Contribution>, research: List<ResearchItem>) {
        val cfg = req.config
        val all = req.participants
        val handles = all.mapIndexed { i, p -> p.id to "M${i + 1}" }.toMap()
        val budget = BudgetTracker(cfg, all, clock)
        val board = ResearchBoard(clock).also { b -> research.forEach { r -> b.add(r.query, r.requestedBy, r.results.map { SearchResult(it.title, it.url, it.snippet) }, r.error) } }
        val fileOps = CouncilFiles(workspace, req.taskId, approver, clock).also { files = it }
        val redactor = Redactor(all.flatMap { listOf(it.provider.apiKey) + it.provider.extraHeaders.values })
        val contributions = ArrayList<Contribution>(history)
        val state = Mutex()
        var seq = history.mapNotNull { it.id.removePrefix("c").toIntOrNull() }.maxOrNull() ?: 0
        val status = HashMap<String, ParticipantStatus>()
        val fails = HashMap<String, Int>()
        val limits = HashMap<String, Int>()
        val dead = HashSet<String>()
        val toolResults = HashMap<String, MutableList<String>>()
        val pendingDelegations = HashMap<String, MutableList<String>>()
        val pendingSearches = ArrayList<Pair<String, String>>()
        val userGroup = ArrayList<String>()
        val userTargeted = HashMap<String, MutableList<String>>()
        val finalPositions = HashMap<String, String>()
        val voteRecords = ArrayList<VoteRecord>()
        var invalidVotes = 0
        val notes = ArrayList<String>()
        val noSearchWarned = AtomicBoolean(false)
        var stopReason: Pair<EndStatus, String>? = null
        var currentRound = history.maxOfOrNull { it.round } ?: 0

        suspend fun emit(e: CouncilEvent) { out.send(e) }
        fun handle(p: Participant) = handles[p.id] ?: "M?"
        fun active() = all.filter { it.enabled && it.id !in dead }
        fun byId(id: String?) = all.firstOrNull { it.id == id }

        fun resolve(name: String): Participant? {
            val n = name.trim().lowercase()
            return all.firstOrNull { handles[it.id]!!.lowercase() == n } ?: all.firstOrNull { it.label.lowercase() == n }
                ?: all.firstOrNull { it.role.name.lowercase() == n || it.role.id == n } ?: all.firstOrNull { it.id.lowercase() == n }
        }

        suspend fun setStatus(p: Participant, s: ParticipantStatus, detail: String? = null) { status[p.id] = s; emit(CouncilEvent.StatusChanged(p.id, s, detail)) }

        suspend fun checkpoint() {
            if (paused.value) {
                if (pauseAnnounced.compareAndSet(false, true)) emit(CouncilEvent.Paused)
                paused.first { !it }
                if (pauseAnnounced.compareAndSet(true, false)) emit(CouncilEvent.Resumed)
            }
        }

        fun contextChars(p: Participant): Int = cfg.contextChars ?: p.contextWindow?.let { (it * 2).coerceIn(8_000, 60_000) } ?: 24_000

        // ---- main flow ---------------------------------------------------------------------------------------------

        suspend fun execute() {
            val pre = CouncilPreflight.check(all, cfg)
            emit(CouncilEvent.Started(req.taskId, pre.warnings + pre.errors))
            if (!pre.canStart || active().isEmpty()) { finish(EndStatus.NO_PARTICIPANTS, "Nothing to run: " + pre.errors.joinToString(" ")); return }
            for (p in all) setStatus(p, if (p.enabled) ParticipantStatus.IDLE else ParticipantStatus.SKIPPED, if (p.enabled) null else "disabled")
            val plan = Planner.plan(cfg, active())
            var stageIdx = 0
            var converged = false
            var lastOpen = true
            for (stage in plan) {
                checkpoint()
                val over = budget.exceeded()
                if (over != null) { stopReason = over; emit(CouncilEvent.Notice(over.second + " Stopping before the next stage.", true)); break }
                drainUserQueue()
                if (stage.kind == StageKind.RESEARCH && (search == null)) { emit(CouncilEvent.Notice("Research stage skipped: no web search provider is configured, so nothing was searched.")); continue }
                if (stage.kind == StageKind.EXECUTE && pendingDelegations.isEmpty()) { emit(CouncilEvent.Notice("Skipped \"${stage.title}\": no tasks were delegated.")); continue }
                val optional = !stage.mandatory && stage.kind in setOf(StageKind.REVIEW, StageKind.DEBATE, StageKind.RESOLVE)
                if (optional && cfg.earlyFinish && currentRound >= 2 && !lastOpen) { converged = true; emit(CouncilEvent.Notice("Skipped \"${stage.title}\": no open disagreements or questions are left.")); continue }
                val members = select(stage)
                if (members.isEmpty()) { emit(CouncilEvent.Notice("Skipped \"${stage.title}\": no available member for it.")); continue }
                if (stage.kind != StageKind.RESEARCH) currentRound++
                val round = if (stage.kind == StageKind.RESEARCH) 0 else currentRound
                emit(CouncilEvent.StageStarted(stageIdx++, round, stage.kind, stage.title, members.map { it.id }))
                val before = contributions.size
                runStage(stage, round, members)
                runPendingSearches()
                if (stage.kind == StageKind.VOTE) emit(CouncilEvent.VotesTallied(tally()))
                lastOpen = when (stage.kind) {
                    StageKind.REVIEW, StageKind.DEBATE, StageKind.RESOLVE -> openIssues().isNotEmpty() || contributions.drop(before).any { it.type == MessageType.DISAGREEMENT || it.type == MessageType.QUESTION || !it.structured }
                    else -> true
                }
                if (stage.kind == StageKind.EXECUTE) pendingDelegations.clear()
            }
            if (converged) notes.add("The council finished early because no disagreements or open questions were left.")
            val result = synthesize()
            emit(CouncilEvent.Finished(result))
        }

        fun select(stage: StagePlan): List<Participant> {
            val act = active()
            val lead = Planner.lead(cfg, act)
            val producer = Planner.producer(cfg, act)
            return when (stage.selector) {
                Selector.ALL -> act
                Selector.LEAD -> listOfNotNull(lead)
                Selector.NON_LEAD -> act.filter { it.id != lead?.id }
                Selector.PRODUCER -> listOfNotNull(producer)
                Selector.NON_PRODUCER -> act.filter { it.id != producer?.id }
                Selector.RESEARCHERS -> act.filter { it.role.id == Roles.RESEARCHER.id }.ifEmpty { listOfNotNull(lead) }
                Selector.ROLES -> act.filter { it.role.id in stage.roleIds }
                Selector.WORKERS -> act.filter { pendingDelegations[it.id]?.isNotEmpty() == true }
            }.let { if (stage.selector == Selector.NON_LEAD && it.isEmpty()) act else it }
        }

        suspend fun drainUserQueue() {
            while (true) {
                val (text, target) = userQueue.poll() ?: break
                val tp = target?.let { byId(it) }
                if (tp == null) userGroup.add(text) else userTargeted.getOrPut(tp.id) { ArrayList() }.add(text)
                val c = Contribution("c${++seq}", req.taskId, req.groupId, null, "You", "User", currentRound, null, MessageType.USER_MESSAGE,
                    text + (tp?.let { "  (to ${it.label})" } ?: ""), createdAt = clock())
                state.withLock { contributions.add(c) }
                emit(CouncilEvent.ContributionAdded(c))
            }
        }

        suspend fun runStage(stage: StagePlan, round: Int, members: List<Participant>) {
            val sem = Semaphore(cfg.maxParallel.coerceIn(1, 16))
            for (p in members) setStatus(p, ParticipantStatus.WAITING)
            coroutineScope {
                members.map { p -> async { sem.withPermit { callMember(p, stage, round) } } }.awaitAll()
            }
        }

        // ---- one call ----------------------------------------------------------------------------------------------

        suspend fun callMember(p: Participant, stage: StagePlan, round: Int) {
            checkpoint()
            val over = budget.exceeded()
            if (over != null) { stopReason = stopReason ?: over; setStatus(p, ParticipantStatus.SKIPPED, over.second); return }
            val messages = buildMessages(p, stage, round)
            setStatus(p, ParticipantStatus.RESPONDING)
            val startedAt = clock()
            val promptChars = messages.sumOf { it.text.length }
            val call = try {
                callModel(p, messages)
            } catch (e: CancellationException) {
                if (e is TimeoutCancellationException) {
                    failMember(p, ProviderException(ErrorKind.TIMEOUT, "No complete answer within the time limit."), promptChars, clock() - startedAt); return
                }
                throw e
            } catch (e: ProviderException) {
                failMember(p, e, promptChars, clock() - startedAt); return
            } catch (e: Exception) {
                failMember(p, ErrorMapper.fromThrowable(e), promptChars, clock() - startedAt); return
            }
            val latency = clock() - startedAt
            val mu = budget.record(p.id, call.usage, promptChars, call.text.length, latency, error = false)
            emit(CouncilEvent.UsageUpdated(mu, budget.snapshot()))
            fails[p.id] = 0; limits[p.id] = 0
            val reply = ReplyParser.parse(redactor.redact(call.text), stage.defaultType)
            if (call.text.isBlank()) { failMember(p, ProviderException(ErrorKind.INVALID_RESPONSE, "The model returned an empty answer."), 0, 0, countUsage = false); return }
            processReply(p, stage, round, reply, call, latency)
            setStatus(p, ParticipantStatus.RESPONDED)
        }

        suspend fun failMember(p: Participant, e: ProviderException, promptChars: Int, latency: Long, countUsage: Boolean = true) {
            if (countUsage) { val mu = budget.record(p.id, null, promptChars, 0, latency, error = true); emit(CouncilEvent.UsageUpdated(mu, budget.snapshot())) }
            when (e.kind) {
                ErrorKind.INVALID_API_KEY, ErrorKind.INSUFFICIENT_CREDITS, ErrorKind.MODEL_NOT_FOUND, ErrorKind.BAD_REQUEST, ErrorKind.CONTENT_BLOCKED -> {
                    dead.add(p.id); setStatus(p, ParticipantStatus.SKIPPED, e.userMessage + " It is skipped for the rest of this task.")
                    notes.add("${p.label} was skipped after: ${e.userMessage}")
                }
                ErrorKind.RATE_LIMITED -> {
                    val n = (limits[p.id] ?: 0) + 1; limits[p.id] = n
                    if (n >= 2) { dead.add(p.id); notes.add("${p.label} hit its rate limit twice and was skipped.") }
                    setStatus(p, ParticipantStatus.LIMIT_REACHED, e.userMessage)
                }
                else -> {
                    val n = (fails[p.id] ?: 0) + 1; fails[p.id] = n
                    if (n >= 2) { dead.add(p.id); notes.add("${p.label} failed twice in a row (${e.userMessage}) and was skipped.") }
                    setStatus(p, ParticipantStatus.FAILED, e.userMessage)
                }
            }
            emit(CouncilEvent.Notice("${p.label}: ${e.userMessage}. The others continue.", true))
        }

        suspend fun callModel(p: Participant, messages: List<ChatMessage>): CallResult {
            val adapter = registry.adapter(p.provider.protocol)
            val chat = ChatRequest(p.modelId, messages, emptyList(), cfg.temperature, cfg.maxOutputTokensPerCall, true, cfg.perCallTimeoutMs)
            val sb = StringBuilder(); var usage: TokenUsage? = null; var finish: FinishReason? = null; var lastReported = 0
            withTimeout(cfg.perCallTimeoutMs * (cfg.maxRetries + 1)) {
                streamWithRetry(cfg.maxRetries, cfg.retryBaseDelayMs, onRetry = { e, attempt, wait ->
                    emit(CouncilEvent.Notice("${p.label}: ${e.userMessage}; retry $attempt in ${wait / 1000.0}s.", true))
                }) { adapter.stream(p.provider, chat, http) }.collect { ev ->
                    when (ev) {
                        is StreamEvent.TextDelta -> { sb.append(ev.text); if (sb.length - lastReported >= 300) { lastReported = sb.length; emit(CouncilEvent.Progress(p.id, sb.length)) } }
                        is StreamEvent.Usage -> usage = usage?.plus(ev.usage) ?: ev.usage
                        is StreamEvent.Finished -> finish = ev.reason
                        else -> {}
                    }
                }
            }
            emit(CouncilEvent.Progress(p.id, sb.length))
            return CallResult(sb.toString(), usage, finish)
        }

        // ---- prompts -----------------------------------------------------------------------------------------------

        fun mayWrite(p: Participant) = cfg.allowFileWrites && workspace != null && p.role.canWriteFiles

        fun visible(p: Participant, stage: StagePlan): List<Contribution> {
            val lead = Planner.lead(cfg, active())
            val real = contributions.filter { it.participantId != null && it.participantId != p.id && !it.duplicate && it.type != MessageType.SYSTEM_NOTE }
            val byOther = real.groupBy { it.participantId!! }
            val out = ArrayList<Contribution>()
            for ((pid, list) in byOther) {
                if ((stage.kind == StageKind.EXECUTE) && pid != lead?.id) continue
                if (stage.kind == StageKind.PROPOSE && stage.selector != Selector.ALL) continue
                if (stage.kind == StageKind.PROPOSE) continue // independent proposals: nobody sees the others' work first
                if (stage.kind == StageKind.RESEARCH) continue
                val first = list.firstOrNull { it.type == MessageType.INITIAL_PROPOSAL }
                val last = list.last()
                if (first != null && first.id != last.id && stage.kind != StageKind.VOTE) out.add(first.copy(text = "(earlier position) " + first.text.take(600)))
                out.add(last)
            }
            return out.sortedBy { it.id.removePrefix("c").toIntOrNull() ?: 0 }
        }

        fun buildMessages(p: Participant, stage: StagePlan, round: Int): List<ChatMessage> {
            val budgetChars = contextChars(p)
            val h = handle(p)
            val searchOk = cfg.allowSearch && search != null
            val secs = ArrayList<Section>()
            secs.add(Section("TASK FROM THE USER", req.task, 0))
            req.previousSummary?.takeIf { it.isNotBlank() }?.let { secs.add(Section("RESULT OF THE PREVIOUS TASK IN THIS GROUP (for reference)", it, 6)) }
            secs.add(Section("MEMBERS", all.filter { it.enabled }.joinToString("\n") { "${handle(it)} = ${it.label}, role ${it.role.name}" + if (it.id == p.id) " (you)" else "" + if (it.id in dead) " [unavailable]" else "" }, 7))
            secs.add(Section("THIS STAGE: ${stage.title} (round $round)", stage.instruction + (if (stage.kind == StageKind.RESOLVE) "\n\nOPEN ISSUES:\n" + openIssues().joinToString("\n").ifBlank { "(none detected)" } else ""), 0))
            val ug = userGroup.joinToString("\n") { "- $it" }
            val ut = userTargeted[p.id]?.joinToString("\n") { "- $it" }.orEmpty()
            secs.add(Section("MESSAGES FROM THE USER", (ug + "\n" + ut).trim(), 1))
            val tr = toolResults.remove(p.id)?.joinToString("\n---\n").orEmpty()
            secs.add(Section("RESULTS OF YOUR EARLIER REQUESTS (file operations, searches, conflicts)", tr, 2))
            val del = pendingDelegations[p.id]?.joinToString("\n") { "- $it" }.orEmpty()
            secs.add(Section("TASKS DELEGATED TO YOU", del, 1))
            val others = visible(p, stage)
            secs.add(Section("TEAM CONTRIBUTIONS", others.joinToString("\n\n") { c -> val a = byId(c.participantId); Prompts.teammate(a?.let { handle(it) } ?: "?", c.participantLabel, c.roleName, c, 3000) }, 3))
            contributions.lastOrNull { it.participantId == p.id && !it.duplicate }?.let { secs.add(Section("YOUR LAST CONTRIBUTION (${it.id})", it.text.take(3000), 4)) }
            secs.add(Section("RESEARCH GATHERED BY THE ORCHESTRATOR", board.digest(minOf(8_000, budgetChars / 3)).ifBlank { if (searchOk) "(no searches yet; put queries in \"search\")" else "" }, 5))
            if (workspace != null && stage.kind != StageKind.VOTE) {
                val ctxFiles = ContextSelector.select(workspace, fileOps, req.task, req.contextPaths, budgetChars / 2)
                secs.add(Section("PROJECT" + (req.projectName?.let { ": $it" } ?: ""), "Files changed by the council:\n" + fileOps.index() + "\n\nRelevant files:\n" + ContextSelector.render(ctxFiles).ifBlank { "(none selected)" }, 8))
            }
            if (req.connectorNotes.isNotEmpty()) secs.add(Section("CONNECTORS AVAILABLE TO THE ORCHESTRATOR", req.connectorNotes.joinToString("\n") { "- $it" }, 9))
            return listOf(ChatMessage.system(Prompts.system(p, h, req, mayWrite(p), searchOk)), Prompts.userMessage(secs, budgetChars))
        }

        // ---- processing replies ------------------------------------------------------------------------------------

        suspend fun processReply(p: Participant, stage: StagePlan, round: Int, reply: Reply, call: CallResult, latency: Long) {
            var type = reply.type ?: stage.defaultType ?: MessageType.REVIEW_COMMENT
            when (stage.kind) {
                StageKind.FINAL -> type = MessageType.FINAL_CONTRIBUTION
                StageKind.VOTE -> type = MessageType.VOTE
                StageKind.EXECUTE -> if (reply.type == null) type = MessageType.TASK_RESULT
                StageKind.DELEGATE -> if (reply.delegations.isNotEmpty()) type = MessageType.TASK_DELEGATION
                else -> {}
            }
            val h = handle(p)
            val ops = ArrayList<String>(); val written = ArrayList<String>()
            for (op in reply.files) {
                if (budget.toolCallsLeft() <= 0) { toolResults.getOrPut(p.id) { ArrayList() }.add("Tool-call budget used up: ${op.op} ${op.path} was not performed."); continue }
                budget.addToolCalls()
                val r = fileOps.apply(p, round, op, mayWrite(p))
                emit(CouncilEvent.FileChanged(r))
                ops.add("${r.op} ${r.path} -> ${if (r.ok) "ok" else "refused"}")
                if (r.ok && r.op in setOf("create", "update", "delete")) { written.add(r.path); fileOps.markResolved(r.path) }
                toolResults.getOrPut(p.id) { ArrayList() }.add("${op.op} ${op.path}: " + (if (r.ok) "OK. " else "NOT DONE. ") + r.message.take(6_000))
                if (r.conflict) fileOps.lastConflict(r.path)?.let { emit(CouncilEvent.ConflictRaised(it)) }
            }
            if (reply.search.isNotEmpty()) {
                if (!cfg.allowSearch || search == null) {
                    toolResults.getOrPut(p.id) { ArrayList() }.add("Web search is not available, so your search request was not run. Do not claim any search results.")
                    if (noSearchWarned.compareAndSet(false, true)) emit(CouncilEvent.Notice("${p.label} asked for a web search but none is available; nothing was searched.", true))
                } else for (q in reply.search) state.withLock { if (pendingSearches.none { board.normalize(it.first) == board.normalize(q) }) pendingSearches.add(q to p.label) }
            }
            if (reply.delegations.isNotEmpty()) {
                for (d in reply.delegations) {
                    val target = resolve(d.to)
                    if (target == null || target.id in dead) {
                        toolResults.getOrPut(p.id) { ArrayList() }.add("Delegation to '${d.to}' could not be delivered (unknown or unavailable member).")
                        emit(CouncilEvent.Notice("${p.label} delegated to '${d.to}', who is not available; ignored.", true)); continue
                    }
                    state.withLock { pendingDelegations.getOrPut(target.id) { ArrayList() }.add("From $h (${p.role.name}): ${d.task}") }
                }
            } else if (stage.kind == StageKind.DELEGATE && round <= 2 && pendingDelegations.isEmpty() && contributions.none { it.type == MessageType.TASK_DELEGATION }) {
                // The manager's first reply had no usable delegations: keep going honestly instead of stalling.
                val others = active().filter { it.id != p.id }
                state.withLock { for (o in others) pendingDelegations.getOrPut(o.id) { ArrayList() }.add("From $h: the manager did not delegate in the required format. Do the part of the plan that fits your role (${o.role.name}), based on the manager's message in TEAM CONTRIBUTIONS.") }
                emit(CouncilEvent.Notice("${p.label} gave no valid delegations; every other member was asked to do the part that fits its role.", true))
            }
            var vote = reply.vote
            if (stage.kind == StageKind.VOTE) {
                val target = vote?.let { resolve(it.choice) }
                if (vote == null || target == null) { invalidVotes++; vote = null; emit(CouncilEvent.Notice("${p.label}'s vote was missing or named an unknown option and is not counted.", true)) }
                else { vote = vote.copy(choice = target.id); state.withLock { voteRecords.add(VoteRecord(p.id, p.label, vote)) } }
            }
            reply.position?.let { finalPositions[p.id] = it }
            for (a in reply.proposedActions) memberActions.add("${p.label}: $a")
            val cites = Regex("\\[(R\\d+)\\]").findAll(reply.content).map { it.groupValues[1] }.distinct().toList()
            val known = board.ids()
            val text = reply.content.ifBlank { if (reply.structured) "(no message text)" else call.text.trim() }
            val c = state.withLock {
                val prev = contributions.lastOrNull { it.participantId == p.id && !it.duplicate && it.type != MessageType.USER_MESSAGE }
                val dup = prev != null && prev.type == type && similarity(prev.text, text) > 0.9 && stage.kind !in setOf(StageKind.FINAL, StageKind.VOTE)
                val contribution = Contribution(
                    "c${++seq}", req.taskId, req.groupId, p.id, p.label, p.role.name, round, stage.kind, type, text, reply.replyTo, written, ops,
                    cites.filter { it in known }, cites.filter { it !in known }, reply.structured, dup, call.finish == FinishReason.LENGTH,
                    vote, reply.position, reply.openIssues, clock(), call.usage, latency,
                )
                contributions.add(contribution); contribution
            }
            for (pr in reply.problems) emit(CouncilEvent.Notice("${p.label}: $pr", true))
            if (c.invalidCitations.isNotEmpty()) emit(CouncilEvent.Notice("${p.label} cited ${c.invalidCitations.joinToString()} which do not exist in the shared research; flagged.", true))
            if (c.duplicate) emit(CouncilEvent.Notice("${p.label} repeated an earlier message; it is kept but not forwarded again."))
            if (call.finish == FinishReason.LENGTH) emit(CouncilEvent.Notice("${p.label}'s answer hit the output limit and may be cut off.", true))
            emit(CouncilEvent.ContributionAdded(c))
        }

        suspend fun runPendingSearches() {
            val todo = state.withLock { pendingSearches.toList().also { pendingSearches.clear() } }
            val fn = search ?: return
            if (todo.isEmpty()) return
            val sem = Semaphore(3)
            coroutineScope {
                todo.map { (q, who) ->
                    async {
                        sem.withPermit {
                            if (board.existing(q) != null) return@withPermit
                            if (budget.toolCallsLeft() <= 0) { emit(CouncilEvent.Notice("Search \"$q\" skipped: the tool-call budget is used up.", true)); return@withPermit }
                            budget.addToolCalls()
                            val item = try { board.add(q, who, fn(q, 5), null) } catch (e: CancellationException) { throw e } catch (e: Exception) { board.add(q, who, emptyList(), (e.message ?: "search failed").take(200)) }
                            emit(CouncilEvent.ResearchAdded(item))
                        }
                    }
                }.awaitAll()
            }
        }

        // ---- analysis helpers --------------------------------------------------------------------------------------

        fun similarity(a: String, b: String): Double {
            val x = a.lowercase().split(Regex("\\W+")).filter { it.isNotEmpty() }.toSet(); val y = b.lowercase().split(Regex("\\W+")).filter { it.isNotEmpty() }.toSet()
            if (x.isEmpty() || y.isEmpty()) return 0.0
            return x.intersect(y).size.toDouble() / x.union(y).size
        }

        /** Disagreements, questions and file conflicts nobody has answered yet, as detected by the orchestrator (not by a model). */
        fun openIssues(): List<String> {
            val out = ArrayList<String>()
            val list = contributions.toList()
            fun idx(id: String) = list.indexOfFirst { it.id == id }
            for ((i, d) in list.withIndex()) {
                val a = d.participantId ?: continue
                if (d.type == MessageType.DISAGREEMENT) {
                    val targets = d.replyTo.mapNotNull { rid -> list.firstOrNull { it.id == rid }?.participantId }.filter { it != a }.distinct()
                    val settled = list.drop(i + 1).any { later ->
                        later.participantId == a && (later.type == MessageType.AGREEMENT ||
                            (later.type == MessageType.REVISION && later.replyTo.any { r -> list.firstOrNull { it.id == r }?.participantId in targets }))
                    }
                    val finalOk = finalPositions[a] == "accept"
                    if (!settled && !finalOk) out.add("${handleOf(a)} disagrees${if (targets.isNotEmpty()) " with " + targets.joinToString { handleOf(it) } else ""} (${d.id}): ${d.text.replace('\n', ' ').take(180)}")
                }
                if (d.type == MessageType.QUESTION) {
                    val answered = list.drop(i + 1).any { it.replyTo.contains(d.id) }
                    if (!answered) out.add("Question from ${handleOf(a)} (${d.id}): ${d.text.replace('\n', ' ').take(180)}")
                }
            }
            for (c in fileOps.conflicts()) out.add("Unresolved file conflict on ${c.path}: ${c.proposedBy} proposed changes based on v${c.baseVersion ?: "-"}, file is at v${c.currentVersion}.")
            for ((pid, pos) in finalPositions) if (pos == "reject") out.add("${handleOf(pid)} rejects the direction in its final position.")
            return out.distinct()
        }

        fun handleOf(pid: String) = handles[pid] ?: "?"

        fun tally(): VoteTally {
            val counts = LinkedHashMap<String, Int>()
            for (r in voteRecords) counts[r.vote.choice] = (counts[r.vote.choice] ?: 0) + 1
            val max = counts.values.maxOrNull()
            val top = counts.filter { it.value == max }.keys
            return VoteTally(counts, voteRecords.toList(), if (top.size == 1) top.first() else null, top.size > 1, voteRecords.any { it.vote.blocking }, invalidVotes)
        }

        // ---- synthesis ---------------------------------------------------------------------------------------------

        suspend fun synthesize(): CouncilResult {
            val act = active()
            val stop = stopReason
            val tallied = if (voteRecords.isNotEmpty() || cfg.mode == CouncilMode.DEMOCRATIC) tally() else null
            var syn: Synthesis? = null; var by: String? = null; var raw: String? = null
            if (stop == null && act.isNotEmpty() && contributions.any { it.participantId != null }) {
                val candidates = listOfNotNull(Planner.moderator(cfg, act)) + act.filter { it.id != Planner.moderator(cfg, act)?.id }
                for ((n, m) in candidates.take(3).withIndex()) {
                    checkpoint()
                    if (budget.exceeded() != null) break
                    setStatus(m, ParticipantStatus.RESPONDING, "writing the final result")
                    val msgs = synthesisMessages(m, tallied)
                    val t0 = clock()
                    try {
                        val r = callModel(m, msgs)
                        val mu = budget.record(m.id, r.usage, msgs.sumOf { it.text.length }, r.text.length, clock() - t0, false)
                        emit(CouncilEvent.UsageUpdated(mu, budget.snapshot()))
                        raw = redactor.redact(r.text); syn = ReplyParser.parseSynthesis(raw); by = m.label
                        setStatus(m, ParticipantStatus.RESPONDED)
                        if (n > 0) notes.add("The moderator was unavailable; ${m.label} wrote the final result instead.")
                        if (!syn.structured) notes.add("The final result was not in the requested structure; the moderator's text is shown as written.")
                        break
                    } catch (e: CancellationException) {
                        if (e is TimeoutCancellationException) { setStatus(m, ParticipantStatus.FAILED, "timed out"); continue }
                        throw e
                    } catch (e: Exception) {
                        val pe = if (e is ProviderException) e else ErrorMapper.fromThrowable(e)
                        budget.record(m.id, null, msgs.sumOf { it.text.length }, 0, clock() - t0, true)
                        setStatus(m, ParticipantStatus.FAILED, pe.userMessage)
                        emit(CouncilEvent.Notice("${m.label} could not write the final result: ${pe.userMessage}", true))
                    }
                }
            }
            val detected = openIssues()
            val merged = ArrayList<String>(syn?.remainingDisagreements.orEmpty())
            for (d in detected) if (merged.none { it.contains(d.take(30), true) }) merged.add("(detected by the orchestrator) $d")
            val positions = finalPositions.values
            val acc = positions.count { it == "accept" }; val conc = positions.count { it == "accept_with_concerns" }; val rej = positions.count { it == "reject" }
            val agreementSummary = if (positions.isEmpty()) "No final positions were collected." else "Final positions: $acc accept, $conc accept with concerns, $rej reject (${positions.size} of ${act.size} members)."
            val blocked = tallied?.blockedByConcern == true
            val consensus = syn != null && positions.isNotEmpty() && acc == positions.size && merged.isEmpty() && !blocked && fileOps.conflicts().isEmpty()
            if (blocked) merged.add("A voter raised a blocking concern: ${voteRecords.filter { it.vote.blocking }.joinToString("; ") { it.voterLabel + ": " + (it.vote.blockingReason ?: "no reason given") }}. A majority does not override this.")
            val failed = all.filter { it.id in dead || status[it.id] == ParticipantStatus.FAILED }.map { it.label }
            if (failed.isNotEmpty()) notes.add("Members that failed or were skipped: ${failed.joinToString()}.")
            val unstructured = contributions.count { it.participantId != null && !it.structured }
            if (unstructured > 0) notes.add("$unstructured contribution(s) were not in the required JSON format, so no actions were taken from them.")
            if (stop != null) notes.add(stop.second + " No final synthesis call was made; the latest contributions are listed instead.")
            val snap = budget.snapshot()
            if (snap.costUnknownCalls > 0) notes.add("${snap.costUnknownCalls} call(s) had no reported or computable cost, so total cost is incomplete.")
            val fallback = if (syn == null) contributions.filter { it.participantId != null }.groupBy { it.participantId }.values.joinToString("\n\n") { l -> val c = l.last(); "${c.participantLabel} (${c.roleName}, ${c.type.label}):\n" + c.text.take(1200) } else ""
            val status = when {
                stop != null -> stop.first
                syn == null && contributions.none { it.participantId != null } -> EndStatus.FAILED
                else -> EndStatus.COMPLETED
            }
            return CouncilResult(
                status, syn?.agreedSolution ?: fallback.ifBlank { "No model produced a result." }, syn?.decisions.orEmpty(), syn?.alternatives.orEmpty(), merged, syn?.risks.orEmpty(),
                syn?.plan.orEmpty(), (syn?.proposedActions.orEmpty() + proposedFromMembers()).distinct(),
                consensus, agreementSummary, tallied, fileOps.conflicts(), fileOps.records().map { it.path }, budget.usage(), snap, notes.distinct(), by, if (syn?.structured == false) raw else null,
            )
        }

        val memberActions = ArrayList<String>()
        fun proposedFromMembers(): List<String> = memberActions.distinct()

        fun synthesisMessages(m: Participant, tallied: VoteTally?): List<ChatMessage> {
            val secs = ArrayList<Section>()
            secs.add(Section("TASK FROM THE USER", req.task, 0))
            secs.add(Section("MEMBERS", all.joinToString("\n") { "${handle(it)} = ${it.label}, ${it.role.name}" + if (it.id in dead) " [failed or skipped]" else "" }, 6))
            val finals = contributions.filter { it.type == MessageType.FINAL_CONTRIBUTION && !it.duplicate }
            secs.add(Section("FINAL POSITIONS", finals.joinToString("\n\n") { "${handleOf(it.participantId ?: "")} ${it.participantLabel} (${it.roleName}) position=${it.position ?: "not stated"}:\n${it.text.take(3500)}" }, 1))
            val latest = contributions.filter { it.participantId != null && it.type != MessageType.FINAL_CONTRIBUTION && !it.duplicate }.groupBy { it.participantId }.values.map { it.last() }
            secs.add(Section("LATEST CONTRIBUTIONS", latest.joinToString("\n\n") { "${handleOf(it.participantId ?: "")} ${it.participantLabel} (${it.roleName}, ${it.type.label}, ${it.id}):\n${it.text.take(2500)}" }, 4))
            secs.add(Section("DISAGREEMENTS AND QUESTIONS DETECTED BY THE ORCHESTRATOR", openIssues().joinToString("\n").ifBlank { "(none)" }, 2))
            if (tallied != null) secs.add(Section("VOTES", tallied.records.joinToString("\n") { "${it.voterLabel} -> ${handleOf(it.vote.choice)}${it.vote.confidence?.let { c -> " (confidence $c)" } ?: ""}: ${it.vote.reason.take(300)}${if (it.vote.blocking) " [BLOCKING CONCERN: ${it.vote.blockingReason}]" else ""}" } + "\nCounts: " + tallied.counts.entries.joinToString { handleOf(it.key) + "=" + it.value } + (if (tallied.tie) " (tie)" else "") + (if (tallied.blockedByConcern) "\nA blocking concern was raised; a majority must not override it." else ""), 1))
            secs.add(Section("RESEARCH", board.digest(8_000), 5))
            if (workspace != null) secs.add(Section("FILES CHANGED BY THE COUNCIL", fileOps.index(), 3))
            return listOf(ChatMessage.system(Prompts.system(m, handle(m), req, false, false) + "\n\n" + Prompts.synthesisInstruction()), Prompts.userMessage(secs, contextChars(m)))
        }

        suspend fun finish(status: EndStatus, why: String) {
            emit(CouncilEvent.Finished(CouncilResult(status, why, emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), false, "", null, emptyList(), emptyList(), budget.usage(), budget.snapshot(), listOf(why), null)))
        }

        suspend fun direct(participantId: String, instruction: String, replyTo: List<String>) {
            val p = byId(participantId)
            if (p == null || !p.enabled) { emit(CouncilEvent.Notice("That model is not available.", true)); return }
            val stage = StagePlan(StageKind.REVIEW, "Direct question from the user", instruction, defaultType = MessageType.REVIEW_COMMENT)
            currentRound = (history.maxOfOrNull { it.round } ?: 0)
            emit(CouncilEvent.StageStarted(0, currentRound, StageKind.REVIEW, stage.title, listOf(p.id)))
            userGroup.clear()
            callMember(p, stage, currentRound)
            runPendingSearches()
        }
    }

    private data class CallResult(val text: String, val usage: TokenUsage?, val finish: FinishReason?)
}
