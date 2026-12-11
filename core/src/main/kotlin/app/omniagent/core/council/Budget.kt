package app.omniagent.core.council

import app.omniagent.core.provider.TokenUsage
import app.omniagent.core.usage.Cost

/**
 * Tracks usage per model and against the group's caps. Reported numbers are kept apart from estimates:
 * a characters/4 estimate is used ONLY so a token cap can still stop a run when a provider reports nothing, and
 * a cost cap is only enforced for calls whose cost is reported or computable from a price the user entered.
 * Caps are checked between calls, so calls already in flight can overshoot slightly.
 */
class BudgetTracker(private val config: CouncilConfig, private val participants: List<Participant>, private val now: () -> Long = System::currentTimeMillis) {
    private val startedAt = now()
    private val perModel = LinkedHashMap<String, ModelUsage>()
    private var reportedTokens = 0
    private var estimatedUnreportedTokens = 0
    private var reportedCost = 0.0
    private var anyReportedCost = false
    private var costForCap = 0.0
    private var anyCostForCap = false
    private var costUnknown = 0
    private var toolCalls = 0
    private var requests = 0

    @Synchronized fun record(participantId: String, usage: TokenUsage?, promptChars: Int, completionChars: Int, latencyMs: Long, error: Boolean): ModelUsage {
        val p = participants.firstOrNull { it.id == participantId }
        val cur = perModel[participantId] ?: ModelUsage(participantId)
        requests++
        val u = usage?.takeIf { !it.isEmpty }
        val tokensReported = u?.let { it.totalTokens ?: ((it.promptTokens ?: 0) + (it.completionTokens ?: 0)).takeIf { s -> s > 0 } }
        var unreported = cur.unreportedCalls
        if (tokensReported != null) reportedTokens += tokensReported
        else if (!error || promptChars > 0) { estimatedUnreportedTokens += (promptChars + completionChars) / 4; if (!error) unreported++ }
        val reportedCostCall = u?.costUsd
        val computed = Cost.estimate(u, p?.pricing)
        if (reportedCostCall != null) { reportedCost += reportedCostCall; anyReportedCost = true }
        if (computed != null) { costForCap += computed; anyCostForCap = true } else if (!error) costUnknown++
        val estimatedCost = if (reportedCostCall == null) computed else null
        val next = cur.copy(
            requests = cur.requests + 1,
            promptTokens = sumN(cur.promptTokens, u?.promptTokens),
            completionTokens = sumN(cur.completionTokens, u?.completionTokens),
            reportedCostUsd = sumD(cur.reportedCostUsd, reportedCostCall),
            estimatedCostUsd = sumD(cur.estimatedCostUsd, estimatedCost),
            errors = cur.errors + if (error) 1 else 0,
            latencyMsTotal = cur.latencyMsTotal + latencyMs,
            unreportedCalls = unreported,
        )
        perModel[participantId] = next
        return next
    }

    @Synchronized fun addToolCalls(n: Int = 1) { toolCalls += n }
    @Synchronized fun toolCallsLeft(): Int = (config.maxToolCalls - toolCalls).coerceAtLeast(0)

    @Synchronized fun snapshot(): BudgetSnapshot = BudgetSnapshot(
        reportedTokens, reportedTokens + estimatedUnreportedTokens,
        if (anyReportedCost) reportedCost else null, if (anyCostForCap) costForCap else null,
        costUnknown, toolCalls, requests, now() - startedAt,
    )

    @Synchronized fun usage(): List<ModelUsage> = participants.map { perModel[it.id] ?: ModelUsage(it.id) }

    /** Returns why the run must stop, or null. */
    @Synchronized fun exceeded(): Pair<EndStatus, String>? {
        val s = snapshot()
        if (s.elapsedMs > config.maxDurationMs) return EndStatus.TIMED_OUT to "Maximum task duration (${config.maxDurationMs / 60_000} min) reached."
        config.maxTotalTokens?.let { if (s.tokensForCap >= it) return EndStatus.BUDGET_EXHAUSTED to "Token budget of $it reached." }
        config.maxCostUsd?.let { cap -> s.costForCapUsd?.let { if (it >= cap) return EndStatus.BUDGET_EXHAUSTED to "Cost cap of ${Cost.format(cap)} reached." } }
        return null
    }

    private fun sumN(a: Int?, b: Int?): Int? = if (a == null && b == null) null else (a ?: 0) + (b ?: 0)
    private fun sumD(a: Double?, b: Double?): Double? = if (a == null && b == null) null else (a ?: 0.0) + (b ?: 0.0)
}

data class Preflight(val errors: List<String>, val warnings: List<String>, val worstCaseCalls: Int) { val canStart: Boolean get() = errors.isEmpty() }

object CouncilPreflight {
    fun check(participants: List<Participant>, config: CouncilConfig): Preflight {
        val errors = ArrayList<String>(); val warnings = ArrayList<String>()
        val active = participants.filter { it.enabled }
        if (active.isEmpty()) errors.add("No enabled models in this group.")
        for (p in participants.filter { !it.enabled }) warnings.add("${p.label} is disabled and will not take part.")
        for (p in active) {
            if (p.provider.apiKey.isBlank()) warnings.add("${p.label}: no API key stored. It will only work if the endpoint needs none.")
            if (p.modelId.isBlank()) errors.add("${p.label}: no model selected.")
        }
        if (config.leadId != null && active.none { it.id == config.leadId }) warnings.add("The chosen lead is not an active member; another member will lead.")
        when (config.mode) {
            CouncilMode.DEMOCRATIC -> if (active.size < 3) warnings.add("Voting works best with at least 3 models.")
            CouncilMode.DEBATE, CouncilMode.ROUNDTABLE, CouncilMode.EXPERT_REVIEW -> if (active.size < 2) warnings.add("Only one model is active: there is nobody to discuss with.")
            CouncilMode.MANAGER_WORKERS, CouncilMode.PARALLEL -> if (active.size < 2) warnings.add("Only one model is active: it will manage itself.")
            CouncilMode.CUSTOM -> if (config.customStages.isEmpty()) errors.add("Custom workflow has no stages.")
        }
        val rounds = Planner.plan(config, active.ifEmpty { participants }).size
        val worst = rounds * active.size.coerceAtLeast(1) + 1
        if (worst > 60) warnings.add("Worst case $worst model calls. Lower the rounds or the number of models to control cost.")
        if (config.maxCostUsd != null) {
            val unpriced = active.filter { it.pricing == null && !it.provider.name.contains("openrouter", true) }
            if (unpriced.isNotEmpty()) warnings.add("A cost cap is set but ${unpriced.joinToString { it.label }} has no price entered; its cost can only be enforced if the provider reports it.")
        }
        if (config.maxTotalTokens == null && config.maxCostUsd == null) warnings.add("No token or cost cap is set. Each round calls every model; keep an eye on your provider balance.")
        if (config.allowSearch && participants.none { it.role.id == Roles.RESEARCHER.id }) warnings.add("No Researcher role: models may still request searches through the orchestrator.")
        return Preflight(errors, warnings, worst)
    }
}
