package app.omniagent.ai.data

import app.omniagent.ai.data.db.GroupContributionEntity
import app.omniagent.core.council.BudgetSnapshot
import app.omniagent.core.council.Contribution
import app.omniagent.core.council.CouncilConfig
import app.omniagent.core.council.CouncilMode
import app.omniagent.core.council.CouncilResult
import app.omniagent.core.council.CustomStage
import app.omniagent.core.council.MessageType
import app.omniagent.core.council.ModelUsage
import app.omniagent.core.council.StageKind
import app.omniagent.core.json.Jx
import app.omniagent.core.json.asArray
import app.omniagent.core.json.asBool
import app.omniagent.core.json.asDouble
import app.omniagent.core.json.asInt
import app.omniagent.core.json.asLong
import app.omniagent.core.json.asObject
import app.omniagent.core.json.asString
import app.omniagent.core.provider.TokenUsage
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/** Group limits are stored as JSON so new options never need a schema change. */
object CouncilJson {
    fun encode(c: CouncilConfig): String = Jx.obj(
        "maxRounds" to c.maxRounds, "maxParallel" to c.maxParallel, "maxTotalTokens" to c.maxTotalTokens, "maxCostUsd" to c.maxCostUsd,
        "maxDurationMs" to c.maxDurationMs, "maxToolCalls" to c.maxToolCalls, "perCallTimeoutMs" to c.perCallTimeoutMs, "maxRetries" to c.maxRetries,
        "maxOutputTokensPerCall" to c.maxOutputTokensPerCall, "temperature" to c.temperature, "allowSearch" to c.allowSearch,
        "allowFileWrites" to c.allowFileWrites, "earlyFinish" to c.earlyFinish, "contextChars" to c.contextChars,
        "customStages" to c.customStages.map { mapOf("name" to it.name, "kind" to it.kind.name, "roleIds" to it.roleIds.toList(), "instruction" to it.instruction) },
    ).toString()

    /** [mode], [instructions], [leadId], [moderatorId] live in their own columns/rows and are passed in. */
    fun decode(json: String?, mode: String, instructions: String, leadId: String?, moderatorId: String?): CouncilConfig {
        val o = Jx.parseObject(json) ?: JsonObject(emptyMap())
        val d = CouncilConfig()
        return CouncilConfig(
            mode = runCatching { CouncilMode.valueOf(mode) }.getOrDefault(CouncilMode.ROUNDTABLE),
            maxRounds = (o["maxRounds"].asInt ?: d.maxRounds).coerceIn(1, 12),
            maxParallel = (o["maxParallel"].asInt ?: d.maxParallel).coerceIn(1, 10),
            maxTotalTokens = o["maxTotalTokens"].asInt?.takeIf { it > 0 },
            maxCostUsd = o["maxCostUsd"].asDouble?.takeIf { it > 0 },
            maxDurationMs = (o["maxDurationMs"].asLong ?: d.maxDurationMs).coerceIn(60_000, 4 * 3_600_000L),
            maxToolCalls = (o["maxToolCalls"].asInt ?: d.maxToolCalls).coerceIn(0, 500),
            perCallTimeoutMs = (o["perCallTimeoutMs"].asLong ?: d.perCallTimeoutMs).coerceIn(10_000, 600_000),
            maxRetries = (o["maxRetries"].asInt ?: d.maxRetries).coerceIn(0, 5),
            maxOutputTokensPerCall = o["maxOutputTokensPerCall"].asInt?.takeIf { it > 0 } ?: d.maxOutputTokensPerCall,
            temperature = o["temperature"].asDouble,
            allowSearch = o["allowSearch"].asBool ?: d.allowSearch,
            allowFileWrites = o["allowFileWrites"].asBool ?: d.allowFileWrites,
            earlyFinish = o["earlyFinish"].asBool ?: d.earlyFinish,
            groupInstructions = instructions, leadId = leadId, moderatorId = moderatorId,
            contextChars = o["contextChars"].asInt?.takeIf { it > 0 },
            customStages = o["customStages"].asArray.orEmpty().mapNotNull { e ->
                val s = e.asObject ?: return@mapNotNull null
                val kind = runCatching { StageKind.valueOf(s["kind"].asString ?: "") }.getOrNull() ?: return@mapNotNull null
                CustomStage(s["name"].asString.orEmpty(), kind, s["roleIds"].asArray.orEmpty().mapNotNull { it.asString }.toSet(), s["instruction"].asString.orEmpty())
            },
        )
    }

    fun strings(list: List<String>): String = Jx.from(list).toString()
    fun stringList(json: String?): List<String> = (Jx.parseOrNull(json) as? JsonArray)?.mapNotNull { it.asString } ?: emptyList()

    fun encodeBudget(b: BudgetSnapshot): String = Jx.obj(
        "reportedTokens" to b.reportedTokens, "tokensForCap" to b.tokensForCap, "reportedCostUsd" to b.reportedCostUsd, "costForCapUsd" to b.costForCapUsd,
        "costUnknownCalls" to b.costUnknownCalls, "toolCalls" to b.toolCalls, "requests" to b.requests, "elapsedMs" to b.elapsedMs,
    ).toString()

    fun decodeBudget(json: String?): BudgetSnapshot? {
        val o = Jx.parseObject(json) ?: return null
        return BudgetSnapshot(o["reportedTokens"].asInt ?: 0, o["tokensForCap"].asInt ?: 0, o["reportedCostUsd"].asDouble, o["costForCapUsd"].asDouble,
            o["costUnknownCalls"].asInt ?: 0, o["toolCalls"].asInt ?: 0, o["requests"].asInt ?: 0, o["elapsedMs"].asLong ?: 0)
    }

    fun encodeUsage(u: List<ModelUsage>): String = Jx.from(u.map {
        mapOf("id" to it.participantId, "requests" to it.requests, "in" to it.promptTokens, "out" to it.completionTokens, "reported" to it.reportedCostUsd,
            "estimated" to it.estimatedCostUsd, "errors" to it.errors, "latency" to it.latencyMsTotal, "unreported" to it.unreportedCalls)
    }).toString()

    fun decodeUsage(json: String?): List<ModelUsage> = (Jx.parseOrNull(json) as? JsonArray)?.mapNotNull { e ->
        val o = e.asObject ?: return@mapNotNull null
        ModelUsage(o["id"].asString ?: return@mapNotNull null, o["requests"].asInt ?: 0, o["in"].asInt, o["out"].asInt, o["reported"].asDouble, o["estimated"].asDouble,
            o["errors"].asInt ?: 0, o["latency"].asLong ?: 0, o["unreported"].asInt ?: 0)
    } ?: emptyList()
}

fun Contribution.toEntity(seq: Int) = GroupContributionEntity(
    key = "$taskId:$id", taskId = taskId, cid = id, groupId = groupId, participantId = participantId, participantLabel = participantLabel, roleName = roleName,
    round = round, stage = stage?.name, type = type.name, text = text, replyToJson = CouncilJson.strings(replyTo), filesJson = CouncilJson.strings(files),
    toolOpsJson = CouncilJson.strings(toolOps), citationsJson = CouncilJson.strings(citations), invalidCitationsJson = CouncilJson.strings(invalidCitations),
    openIssuesJson = CouncilJson.strings(openIssues), structured = structured, duplicate = duplicate, truncated = truncated, position = position,
    promptTokens = usage?.promptTokens, completionTokens = usage?.completionTokens, costUsd = usage?.costUsd, latencyMs = latencyMs, seq = seq, createdAt = createdAt,
)

fun GroupContributionEntity.toCore() = Contribution(
    id = cid, taskId = taskId, groupId = groupId, participantId = participantId, participantLabel = participantLabel, roleName = roleName, round = round,
    stage = stage?.let { runCatching { StageKind.valueOf(it) }.getOrNull() }, type = runCatching { MessageType.valueOf(type) }.getOrDefault(MessageType.SYSTEM_NOTE), text = text,
    replyTo = CouncilJson.stringList(replyToJson), files = CouncilJson.stringList(filesJson), toolOps = CouncilJson.stringList(toolOpsJson),
    citations = CouncilJson.stringList(citationsJson), invalidCitations = CouncilJson.stringList(invalidCitationsJson), structured = structured, duplicate = duplicate,
    truncated = truncated, position = position, openIssues = CouncilJson.stringList(openIssuesJson), createdAt = createdAt,
    usage = if (promptTokens == null && completionTokens == null && costUsd == null) null else TokenUsage(promptTokens, completionTokens, null, costUsd), latencyMs = latencyMs,
)

// ---- full config snapshot and result storage -----------------------------------------------------------------------

fun CouncilJson.encodeFull(c: CouncilConfig): String {
    val o = Jx.parseObject(encode(c))!!.toMutableMap()
    o["mode"] = Jx.from(c.mode.name); o["instructions"] = Jx.from(c.groupInstructions); o["leadId"] = Jx.from(c.leadId); o["moderatorId"] = Jx.from(c.moderatorId)
    return JsonObject(o).toString()
}

fun CouncilJson.decodeFull(json: String?): CouncilConfig {
    val o = Jx.parseObject(json) ?: JsonObject(emptyMap())
    return decode(json, o["mode"].asString ?: "ROUNDTABLE", o["instructions"].asString.orEmpty(), o["leadId"].asString, o["moderatorId"].asString)
}

object CouncilResultJson {
    fun encode(r: app.omniagent.core.council.CouncilResult): String = Jx.obj(
        "status" to r.status.name, "agreedSolution" to r.agreedSolution, "decisions" to r.decisions, "alternatives" to r.alternatives,
        "remaining" to r.remainingDisagreements, "risks" to r.risks, "plan" to r.plan, "actions" to r.proposedActions, "consensus" to r.consensusReached,
        "agreement" to r.agreementSummary, "notes" to r.notes, "by" to r.synthesizedBy, "raw" to r.rawSynthesis, "files" to r.filesChanged,
        "votes" to r.votes?.let { v -> mapOf("counts" to v.counts, "winner" to v.winner, "tie" to v.tie, "blocked" to v.blockedByConcern, "invalid" to v.invalidVotes,
            "records" to v.records.map { mapOf("voter" to it.voterId, "label" to it.voterLabel, "choice" to it.vote.choice, "confidence" to it.vote.confidence, "reason" to it.vote.reason, "blocking" to it.vote.blocking, "blockingReason" to it.vote.blockingReason) }) },
        "conflicts" to r.unresolvedConflicts.map { mapOf("path" to it.path, "base" to it.baseVersion, "current" to it.currentVersion, "owner" to it.currentOwner, "by" to it.proposedBy, "content" to it.proposedContent, "round" to it.round) },
        "usage" to Jx.parse(CouncilJson.encodeUsage(r.usage)), "budget" to Jx.parse(CouncilJson.encodeBudget(r.budget)),
    ).toString()

    fun decode(json: String?): app.omniagent.core.council.CouncilResult? {
        val o = Jx.parseObject(json) ?: return null
        fun list(k: String) = o[k].asArray.orEmpty().mapNotNull { it.asString }
        val v = o["votes"].asObject
        val tally = v?.let {
            app.omniagent.core.council.VoteTally(
                it["counts"].asObject?.entries?.associate { (k, x) -> k to (x.asInt ?: 0) } ?: emptyMap(),
                it["records"].asArray.orEmpty().mapNotNull { e -> val r = e.asObject ?: return@mapNotNull null
                    app.omniagent.core.council.VoteRecord(r["voter"].asString ?: "", r["label"].asString ?: "", app.omniagent.core.council.Vote(r["choice"].asString ?: "", r["confidence"].asDouble, r["reason"].asString ?: "", r["blocking"].asBool ?: false, r["blockingReason"].asString)) },
                it["winner"].asString, it["tie"].asBool ?: false, it["blocked"].asBool ?: false, it["invalid"].asInt ?: 0)
        }
        return app.omniagent.core.council.CouncilResult(
            runCatching { app.omniagent.core.council.EndStatus.valueOf(o["status"].asString ?: "") }.getOrDefault(app.omniagent.core.council.EndStatus.FAILED),
            o["agreedSolution"].asString.orEmpty(), list("decisions"), list("alternatives"), list("remaining"), list("risks"), list("plan"), list("actions"),
            o["consensus"].asBool ?: false, o["agreement"].asString.orEmpty(), tally,
            o["conflicts"].asArray.orEmpty().mapNotNull { e -> val c = e.asObject ?: return@mapNotNull null
                app.omniagent.core.council.FileConflict(c["path"].asString ?: "", c["base"].asInt, c["current"].asInt ?: 0, c["owner"].asString, c["by"].asString ?: "", c["content"].asString ?: "", c["round"].asInt ?: 0) },
            list("files"), CouncilJson.decodeUsage(o["usage"]?.toString()), CouncilJson.decodeBudget(o["budget"]?.toString()) ?: BudgetSnapshot(0, 0, null, null, 0, 0, 0, 0),
            list("notes"), o["by"].asString, o["raw"].asString,
        )
    }
}
