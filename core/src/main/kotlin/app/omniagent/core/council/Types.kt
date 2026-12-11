package app.omniagent.core.council

import app.omniagent.core.provider.ProviderConfig
import app.omniagent.core.provider.TokenUsage
import app.omniagent.core.usage.Pricing

/** Structured message types exchanged between council members (spec section 10) plus USER and VOTE. */
enum class MessageType(val wire: String, val label: String) {
    INITIAL_PROPOSAL("initial_proposal", "Initial proposal"),
    RESEARCH_FINDING("research_finding", "Research finding"),
    REVIEW_COMMENT("review_comment", "Review comment"),
    AGREEMENT("agreement", "Agreement"),
    DISAGREEMENT("disagreement", "Disagreement"),
    QUESTION("question", "Question"),
    REVISION("revision", "Revision"),
    TASK_DELEGATION("task_delegation", "Task delegation"),
    TASK_RESULT("task_result", "Task result"),
    CONSENSUS_PROPOSAL("consensus_proposal", "Consensus proposal"),
    FINAL_CONTRIBUTION("final_contribution", "Final contribution"),
    VOTE("vote", "Vote"),
    USER_MESSAGE("user_message", "You"),
    SYSTEM_NOTE("system_note", "Note");

    companion object {
        fun fromWire(s: String?): MessageType? {
            val k = s?.trim()?.lowercase()?.replace(' ', '_')?.replace('-', '_') ?: return null
            return entries.firstOrNull { it.wire == k }
        }
    }
}

enum class CouncilMode(val label: String, val blurb: String) {
    ROUNDTABLE("Roundtable", "Everyone proposes independently, then reviews and discusses the others' ideas. Best for research and brainstorming."),
    MANAGER_WORKERS("Manager and workers", "One model plans and delegates; the others do the work and report back. Best for complex projects."),
    DEBATE("Debate", "Models challenge each other's approaches, rebut and revise. Best for architecture and technical decisions."),
    PARALLEL("Parallel execution", "A coordinator splits the work, models handle separate parts at the same time, then it is integrated and reviewed."),
    EXPERT_REVIEW("Expert review", "One model produces the solution, the others review it from their own angle, then it is revised."),
    DEMOCRATIC("Democratic consensus", "Models propose, then vote with reasons. A majority never overrides a raised blocking concern."),
    CUSTOM("Custom workflow", "Your own sequence of stages."),
}

enum class StageKind { RESEARCH, PROPOSE, REVIEW, DEBATE, DELEGATE, EXECUTE, VOTE, RESOLVE, FINAL }

data class CouncilRole(
    val id: String,
    val name: String,
    val instructions: String,
    /** May create or change project files through the orchestrator. */
    val canWriteFiles: Boolean = false,
    val isLeadCapable: Boolean = false,
    val builtin: Boolean = true,
)

object Roles {
    val LEAD_ARCHITECT = CouncilRole("lead_architect", "Lead Architect", "Coordinate the task, plan the implementation, organise the group, make recommendations and drive the final synthesis. Keep the plan concrete.", canWriteFiles = true, isLeadCapable = true)
    val RESEARCHER = CouncilRole("researcher", "Researcher", "Investigate facts. Ask the orchestrator to search the web using the \"search\" field, collect evidence, and cite sources by their [R#] id. Never claim a search happened unless a [R#] result exists.")
    val DEVELOPER = CouncilRole("developer", "Developer", "Write code and project files, build project structure and implement features. Deliver complete, working file contents through the \"files\" field.", canWriteFiles = true)
    val CODE_REVIEWER = CouncilRole("code_reviewer", "Code Reviewer", "Review generated code and plans. Find bugs, missing pieces and inconsistencies, and suggest concrete fixes.")
    val SECURITY_EXPERT = CouncilRole("security_expert", "Security Expert", "Review security risks: permissions, credential handling, unsafe implementations, data exposure. Raise a blocking concern when something is unsafe.")
    val UX_DESIGNER = CouncilRole("ux_designer", "UI/UX Designer", "Plan interfaces and layouts and improve usability. Provide concrete screen structure and, if asked, UI files.", canWriteFiles = true)
    val PERFORMANCE = CouncilRole("performance_analyst", "Performance Analyst", "Identify inefficient designs and recommend measurable optimisations.")
    val QA = CouncilRole("qa_analyst", "Tester / Quality Analyst", "Check requirements coverage, find missing functionality and inconsistencies, and write test plans.")
    val MODERATOR = CouncilRole("moderator", "Moderator", "Organise the discussion, summarise contributions, identify conflicts and produce an honest final consensus. Never claim agreement that does not exist.", isLeadCapable = true)
    val ANALYST = CouncilRole("analyst", "Analyst", "Analyse the problem from the data and evidence available and state assumptions explicitly.")
    val FACT_CHECKER = CouncilRole("fact_checker", "Fact Checker", "Check claims made by others against the research results. Mark anything unsupported.")
    val STRATEGIST = CouncilRole("strategist", "Strategist", "Propose strategy options with trade-offs and a recommendation.")
    val CRITIC = CouncilRole("critic", "Critic", "Challenge assumptions and find the weakest points in every proposal, constructively.")
    val GENERALIST = CouncilRole("generalist", "Council Member", "Contribute your own independent reasoning to the task.")

    val all = listOf(LEAD_ARCHITECT, RESEARCHER, DEVELOPER, CODE_REVIEWER, SECURITY_EXPERT, UX_DESIGNER, PERFORMANCE, QA, MODERATOR, ANALYST, FACT_CHECKER, STRATEGIST, CRITIC, GENERALIST)
    fun byId(id: String?): CouncilRole? = all.firstOrNull { it.id == id }
    fun custom(name: String, instructions: String, canWriteFiles: Boolean = false) =
        CouncilRole("custom_" + name.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_'), name.trim(), instructions.trim(), canWriteFiles, builtin = false)
}

/** One configured account + model that takes part. [provider] holds the credential; it is never put into any prompt. */
data class Participant(
    val id: String,
    val label: String,
    val provider: ProviderConfig,
    val modelId: String,
    val role: CouncilRole,
    val enabled: Boolean = true,
    val pricing: Pricing? = null,
    val contextWindow: Int? = null,
)

data class CustomStage(val name: String, val kind: StageKind, val roleIds: Set<String> = emptySet(), val instruction: String = "")

data class CouncilConfig(
    val mode: CouncilMode = CouncilMode.ROUNDTABLE,
    /** Total rounds including the final-positions round. Synthesis by the moderator comes after and is not a round. */
    val maxRounds: Int = 5,
    val maxParallel: Int = 3,
    val maxTotalTokens: Int? = null,
    val maxCostUsd: Double? = null,
    val maxDurationMs: Long = 20 * 60_000L,
    val maxToolCalls: Int = 30,
    val perCallTimeoutMs: Long = 120_000,
    val maxRetries: Int = 2,
    val retryBaseDelayMs: Long = 1_000,
    val maxOutputTokensPerCall: Int? = 4096,
    val temperature: Double? = null,
    val allowSearch: Boolean = true,
    val allowFileWrites: Boolean = true,
    val earlyFinish: Boolean = true,
    val groupInstructions: String = "",
    val leadId: String? = null,
    val moderatorId: String? = null,
    val customStages: List<CustomStage> = emptyList(),
    /** Characters of context sent to each participant per call (null = derived from its context window or 24,000). */
    val contextChars: Int? = null,
)

enum class ParticipantStatus { IDLE, WAITING, RESPONDING, RESPONDED, FAILED, SKIPPED, LIMIT_REACHED }

data class Vote(val choice: String, val confidence: Double?, val reason: String, val blocking: Boolean, val blockingReason: String?)

data class Contribution(
    val id: String,
    val taskId: String,
    val groupId: String,
    val participantId: String?,
    val participantLabel: String,
    val roleName: String,
    val round: Int,
    val stage: StageKind?,
    val type: MessageType,
    val text: String,
    val replyTo: List<String> = emptyList(),
    val files: List<String> = emptyList(),
    val toolOps: List<String> = emptyList(),
    val citations: List<String> = emptyList(),
    val invalidCitations: List<String> = emptyList(),
    /** False when the model did not answer in the required JSON format; text is shown as written. */
    val structured: Boolean = true,
    val duplicate: Boolean = false,
    val truncated: Boolean = false,
    val vote: Vote? = null,
    val position: String? = null,
    val openIssues: List<String> = emptyList(),
    val createdAt: Long = 0,
    val usage: TokenUsage? = null,
    val latencyMs: Long? = null,
)

data class ResearchResultItem(val title: String, val url: String, val snippet: String)
data class ResearchItem(val id: String, val query: String, val requestedBy: String, val results: List<ResearchResultItem>, val error: String?, val at: Long, val injectionWarnings: List<String> = emptyList())

data class ModelUsage(
    val participantId: String,
    val requests: Int = 0,
    val promptTokens: Int? = null,
    val completionTokens: Int? = null,
    val reportedCostUsd: Double? = null,
    val estimatedCostUsd: Double? = null,
    val errors: Int = 0,
    val latencyMsTotal: Long = 0,
    /** Calls where the provider reported no token numbers (their tokens are only estimated for budget checks). */
    val unreportedCalls: Int = 0,
)

data class BudgetSnapshot(
    val reportedTokens: Int,
    /** Reported tokens plus a characters/4 estimate for calls that reported nothing; used only for the token cap. */
    val tokensForCap: Int,
    val reportedCostUsd: Double?,
    val costForCapUsd: Double?,
    val costUnknownCalls: Int,
    val toolCalls: Int,
    val requests: Int,
    val elapsedMs: Long,
)

data class FileOpResult(val participantId: String, val op: String, val path: String, val ok: Boolean, val message: String, val version: Int? = null, val conflict: Boolean = false)

data class FileConflict(val path: String, val baseVersion: Int?, val currentVersion: Int, val currentOwner: String?, val proposedBy: String, val proposedContent: String, val round: Int, val resolved: Boolean = false)

data class VoteRecord(val voterId: String, val voterLabel: String, val vote: Vote)
data class VoteTally(val counts: Map<String, Int>, val records: List<VoteRecord>, val winner: String?, val tie: Boolean, val blockedByConcern: Boolean, val invalidVotes: Int)

enum class EndStatus { COMPLETED, FAILED, BUDGET_EXHAUSTED, TIMED_OUT, NO_PARTICIPANTS }

data class CouncilResult(
    val status: EndStatus,
    val agreedSolution: String,
    val decisions: List<String>,
    val alternatives: List<String>,
    val remainingDisagreements: List<String>,
    val risks: List<String>,
    val plan: List<String>,
    /** Things the council suggests that need the user: nothing in this list has been executed. */
    val proposedActions: List<String>,
    val consensusReached: Boolean,
    val agreementSummary: String,
    val votes: VoteTally?,
    val unresolvedConflicts: List<FileConflict>,
    val filesChanged: List<String>,
    val usage: List<ModelUsage>,
    val budget: BudgetSnapshot,
    val notes: List<String>,
    val synthesizedBy: String?,
    val rawSynthesis: String? = null,
)

sealed class CouncilEvent {
    data class Started(val taskId: String, val warnings: List<String>) : CouncilEvent()
    data class StageStarted(val index: Int, val round: Int, val kind: StageKind, val title: String, val participantIds: List<String>) : CouncilEvent()
    data class StatusChanged(val participantId: String, val status: ParticipantStatus, val detail: String? = null) : CouncilEvent()
    data class Progress(val participantId: String, val chars: Int) : CouncilEvent()
    data class ContributionAdded(val contribution: Contribution) : CouncilEvent()
    data class ResearchAdded(val item: ResearchItem) : CouncilEvent()
    data class FileChanged(val result: FileOpResult) : CouncilEvent()
    data class ConflictRaised(val conflict: FileConflict) : CouncilEvent()
    data class UsageUpdated(val usage: ModelUsage, val budget: BudgetSnapshot) : CouncilEvent()
    data class Notice(val text: String, val warning: Boolean = false) : CouncilEvent()
    object Paused : CouncilEvent()
    object Resumed : CouncilEvent()
    data class VotesTallied(val tally: VoteTally) : CouncilEvent()
    data class Finished(val result: CouncilResult) : CouncilEvent()
}

data class CouncilRequest(
    val taskId: String,
    val groupId: String,
    val task: String,
    val participants: List<Participant>,
    val config: CouncilConfig,
    /** Final result of an earlier task in this group, for "ask the group to improve it". */
    val previousSummary: String? = null,
    /** Project files the user explicitly wants every participant to see. */
    val contextPaths: List<String> = emptyList(),
    val projectName: String? = null,
    /** Honest one-line descriptions of the connectors available (e.g. "Web search: Brave"). */
    val connectorNotes: List<String> = emptyList(),
)

/** A consequential action needing the user's explicit yes (file deletion). */
data class PendingApproval(val participantLabel: String, val summary: String)
