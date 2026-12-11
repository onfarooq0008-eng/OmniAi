package app.omniagent.core.council

enum class Selector { ALL, LEAD, NON_LEAD, PRODUCER, NON_PRODUCER, WORKERS, RESEARCHERS, ROLES }

data class StagePlan(
    val kind: StageKind,
    val title: String,
    val instruction: String,
    val selector: Selector = Selector.ALL,
    val roleIds: Set<String> = emptySet(),
    /** A mandatory stage is never skipped by the early-finish rule. */
    val mandatory: Boolean = false,
    val defaultType: MessageType? = null,
)

/** Turns a mode + limits into the ordered stages ("rounds") of one task. The orchestrator may still skip stages when nothing is left to discuss. */
object Planner {
    fun lead(config: CouncilConfig, ps: List<Participant>): Participant? =
        ps.firstOrNull { it.id == config.leadId } ?: ps.firstOrNull { it.role.id == Roles.LEAD_ARCHITECT.id } ?: ps.firstOrNull { it.role.isLeadCapable } ?: ps.firstOrNull()

    fun moderator(config: CouncilConfig, ps: List<Participant>): Participant? =
        ps.firstOrNull { it.id == config.moderatorId } ?: ps.firstOrNull { it.role.id == Roles.MODERATOR.id } ?: lead(config, ps)

    fun producer(config: CouncilConfig, ps: List<Participant>): Participant? =
        ps.firstOrNull { it.role.canWriteFiles && it.role.id != Roles.LEAD_ARCHITECT.id && it.role.id != Roles.MODERATOR.id } ?: lead(config, ps)

    private val PROPOSE = StagePlan(StageKind.PROPOSE, "Independent proposals",
        "Give your own independent analysis and proposal for the task, from your role's point of view. Do not wait for the others and do not guess what they will say.", defaultType = MessageType.INITIAL_PROPOSAL)
    private val REVIEW = StagePlan(StageKind.REVIEW, "Review each other",
        "Read your teammates' contributions. Agree, disagree, point out mistakes or gaps, suggest improvements, or ask questions, each time naming the contribution you answer in reply_to. Apply your own role's expertise. If your own proposal needs changes, send a revision.", defaultType = MessageType.REVIEW_COMMENT)
    private val DEBATE = StagePlan(StageKind.DEBATE, "Debate and improve",
        "Answer the critiques made against you: defend your position with reasons, concede what was right, or revise it. Propose improvements to others' ideas and move toward the best combined solution. Say clearly what you still disagree with.", defaultType = MessageType.REVIEW_COMMENT)
    private val RESOLVE = StagePlan(StageKind.RESOLVE, "Resolve disagreements",
        "Only the open disagreements and questions listed below matter now. For each, propose how to settle it, or state plainly that you still disagree and why. Do not restate settled points.", defaultType = MessageType.CONSENSUS_PROPOSAL)
    private val FINAL = StagePlan(StageKind.FINAL, "Final positions",
        "Give your final position: your final recommendation in \"content\", and set \"position\" to accept (you support the group's direction), accept_with_concerns (list them in open_issues) or reject. Do not pretend to agree.", mandatory = true, defaultType = MessageType.FINAL_CONTRIBUTION)

    fun plan(config: CouncilConfig, ps: List<Participant>): List<StagePlan> {
        val core: List<StagePlan> = when (config.mode) {
            CouncilMode.ROUNDTABLE -> listOf(PROPOSE, REVIEW, DEBATE, RESOLVE)
            CouncilMode.DEBATE -> listOf(
                PROPOSE.copy(instruction = "Argue for the approach you believe is best for the task and say why alternatives are worse. Be specific so others can attack it."),
                DEBATE.copy(title = "Challenge the other approaches", mandatory = true, instruction = "Attack the other proposals: find concrete weaknesses, risks and wrong assumptions. Name the contribution you criticise in reply_to. Use disagreement for real disagreements."),
                DEBATE.copy(title = "Rebut and revise"),
                RESOLVE,
            )
            CouncilMode.EXPERT_REVIEW -> listOf(
                PROPOSE.copy(title = "Main solution", selector = Selector.PRODUCER, instruction = "You are the producer. Deliver the main solution for the task. If it involves files, write them through the \"files\" field."),
                REVIEW.copy(title = "Expert reviews", selector = Selector.NON_PRODUCER, mandatory = true, instruction = "Review the producer's solution strictly from your own role's expertise. List concrete problems and fixes. Say agreement if you find nothing wrong."),
                RESOLVE.copy(title = "Producer revises", selector = Selector.PRODUCER, defaultType = MessageType.REVISION, instruction = "Address each review comment: fix it, or explain why you will not. Send the revised solution (and updated files)."),
                REVIEW.copy(title = "Check the revision", selector = Selector.NON_PRODUCER, instruction = "Check whether the producer's revision fixed your concerns. Agree or list what is still wrong."),
            )
            CouncilMode.MANAGER_WORKERS -> listOf(
                StagePlan(StageKind.DELEGATE, "Plan and delegate", "You are the manager. Plan the work and delegate concrete, non-overlapping tasks to the other members using \"delegations\" (to = their handle). Put the overall plan in content.", Selector.LEAD, mandatory = true, defaultType = MessageType.TASK_DELEGATION),
                StagePlan(StageKind.EXECUTE, "Workers execute", "Do the tasks delegated to you, within your role. Deliver results in content and any files in \"files\".", Selector.WORKERS, mandatory = true, defaultType = MessageType.TASK_RESULT),
                StagePlan(StageKind.DELEGATE, "Manager reviews results", "Review the workers' results. If something is missing or wrong, delegate fixes; if the work is complete, delegate nothing and say so.", Selector.LEAD, defaultType = MessageType.TASK_DELEGATION),
                StagePlan(StageKind.EXECUTE, "Workers revise", "Apply the manager's requested fixes.", Selector.WORKERS, defaultType = MessageType.TASK_RESULT),
                REVIEW.copy(title = "Review the combined result"),
            )
            CouncilMode.PARALLEL -> listOf(
                StagePlan(StageKind.DELEGATE, "Split the work", "You are the coordinator. Split the task into independent parts, exactly one per member, with no overlap, and assign them with \"delegations\" (to = handle). Say how the parts will be integrated.", Selector.LEAD, mandatory = true, defaultType = MessageType.TASK_DELEGATION),
                StagePlan(StageKind.EXECUTE, "Parallel work", "Do only your assigned part. Deliver it in content and files.", Selector.WORKERS, mandatory = true, defaultType = MessageType.TASK_RESULT),
                REVIEW.copy(title = "Integrate and review", instruction = "Review the combined parts. Coordinator: integrate them and list mismatches. Others: review from your role and report problems in the parts of others."),
                StagePlan(StageKind.DELEGATE, "Assign fixes", "List remaining mismatches or defects as delegations. If there are none, delegate nothing.", Selector.LEAD, defaultType = MessageType.TASK_DELEGATION),
                StagePlan(StageKind.EXECUTE, "Apply fixes", "Apply the fixes assigned to you.", Selector.WORKERS, defaultType = MessageType.TASK_RESULT),
            )
            CouncilMode.DEMOCRATIC -> listOf(
                PROPOSE,
                REVIEW.copy(title = "Short critiques", instruction = "Give a brief critique of each other proposal. Do not vote yet."),
                StagePlan(StageKind.VOTE, "Vote", "Vote for the single best proposal (choice = the handle of the member who wrote it, you may vote for your own). Give your reason, optionally a confidence from 0 to 1, and set blocking_concern=true with blocking_reason only if the winning option would be unsafe, insecure or contradict established facts.", mandatory = true, defaultType = MessageType.VOTE),
            )
            CouncilMode.CUSTOM -> config.customStages.map {
                StagePlan(it.kind, it.name.ifBlank { it.kind.name.lowercase() }, it.instruction.ifBlank { defaultInstruction(it.kind) },
                    if (it.roleIds.isEmpty()) Selector.ALL else Selector.ROLES, it.roleIds, mandatory = true, defaultType = defaultType(it.kind))
            }
        }.filter { true }
        val rounds = config.maxRounds.coerceAtLeast(1)
        val trimmed = if (rounds == 1) core.take(1) else core.take(rounds - 1)
        val withFinal = if (rounds == 1 || trimmed.any { it.kind == StageKind.FINAL }) trimmed else trimmed + FINAL
        val research = if (config.allowSearch) listOf(StagePlan(StageKind.RESEARCH, "Research",
            "Decide what facts need checking on the web for this task. Put up to 3 focused queries in \"search\". The orchestrator will run them and share the results with everyone. Do not draw conclusions yet.", Selector.RESEARCHERS, defaultType = MessageType.RESEARCH_FINDING)) else emptyList()
        return research + withFinal
    }

    fun defaultType(k: StageKind): MessageType? = when (k) {
        StageKind.RESEARCH -> MessageType.RESEARCH_FINDING; StageKind.PROPOSE -> MessageType.INITIAL_PROPOSAL
        StageKind.REVIEW, StageKind.DEBATE -> MessageType.REVIEW_COMMENT; StageKind.RESOLVE -> MessageType.CONSENSUS_PROPOSAL
        StageKind.DELEGATE -> MessageType.TASK_DELEGATION; StageKind.EXECUTE -> MessageType.TASK_RESULT
        StageKind.VOTE -> MessageType.VOTE; StageKind.FINAL -> MessageType.FINAL_CONTRIBUTION
    }

    fun defaultInstruction(k: StageKind): String = when (k) {
        StageKind.RESEARCH -> "Request the web searches needed for this task."
        StageKind.PROPOSE -> "Give your own independent proposal."
        StageKind.REVIEW -> "Review the other contributions from your role's point of view."
        StageKind.DEBATE -> "Challenge, defend or revise positions."
        StageKind.DELEGATE -> "Delegate concrete tasks to the other members."
        StageKind.EXECUTE -> "Do the tasks delegated to you."
        StageKind.VOTE -> "Vote for the best proposal and give your reason."
        StageKind.RESOLVE -> "Resolve the open disagreements."
        StageKind.FINAL -> "Give your final position."
    }
}
