package app.omniagent.ai.data.repo

import app.omniagent.ai.data.CouncilJson
import app.omniagent.ai.data.db.AIGroupEntity
import app.omniagent.ai.data.db.AIGroupMemberEntity
import app.omniagent.ai.data.db.AIGroupRoleEntity
import app.omniagent.ai.data.db.AppDatabase
import app.omniagent.ai.data.db.ProviderEntity
import app.omniagent.core.council.CouncilConfig
import app.omniagent.core.council.CouncilMode
import app.omniagent.core.council.CouncilRole
import app.omniagent.core.council.Participant
import app.omniagent.core.council.Roles
import app.omniagent.core.provider.ProviderConfig
import app.omniagent.core.provider.Protocols
import app.omniagent.core.usage.Pricing
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import java.util.UUID

data class CouncilTemplate(val id: String, val name: String, val description: String, val icon: String, val mode: CouncilMode, val roleIds: List<String>, val instructions: String)

object CouncilTemplates {
    val all = listOf(
        CouncilTemplate("android", "Android Development Team", "Architect, Android developer, UI designer, security and code review.", "🤖", CouncilMode.MANAGER_WORKERS,
            listOf("lead_architect", "developer", "ux_designer", "security_expert", "code_reviewer"), "Target Android with Kotlin and Jetpack Compose. Do not run code; deliver files for review."),
        CouncilTemplate("website", "Website Development Team", "Web architect, frontend and backend developers, UI designer, QA.", "🌐", CouncilMode.PARALLEL,
            listOf("lead_architect", "developer", "developer", "ux_designer", "qa_analyst"), "Produce a static, previewable website unless told otherwise."),
        CouncilTemplate("research", "Research Council", "Two researchers, a fact checker, an analyst and a moderator.", "🔎", CouncilMode.ROUNDTABLE,
            listOf("researcher", "researcher", "fact_checker", "analyst", "moderator"), "Separate verified facts (with [R#] sources) from opinions."),
        CouncilTemplate("business", "Business Team", "Market researcher, strategist, financial analyst, critic and moderator.", "📈", CouncilMode.DEBATE,
            listOf("researcher", "strategist", "analyst", "critic", "moderator"), "State assumptions and numbers explicitly; do not invent market data."),
        CouncilTemplate("software", "Software Development Team", "Architect, developer, code reviewer, QA and security.", "💻", CouncilMode.EXPERT_REVIEW,
            listOf("lead_architect", "developer", "code_reviewer", "qa_analyst", "security_expert"), ""),
        CouncilTemplate("general", "General AI Council", "Three generalists who discuss and vote.", "🧠", CouncilMode.ROUNDTABLE,
            listOf("lead_architect", "generalist", "critic"), ""),
        CouncilTemplate("custom", "Custom AI Team", "Start empty and add your own models and roles.", "✨", CouncilMode.ROUNDTABLE, emptyList(), ""),
    )
}

data class MemberView(
    val member: AIGroupMemberEntity,
    val providerName: String,
    val providerEnabled: Boolean,
    val providerMissing: Boolean,
    val modelName: String,
    val contextWindow: Int?,
    val tools: String,
    val vision: String,
    val connection: String,
    val connectionOk: Boolean?,
    val hasKey: Boolean,
    val roleName: String,
)

class CouncilRepository(private val db: AppDatabase, private val providers: ProviderRepository) {
    private val dao get() = db.council()

    fun observeGroups(): Flow<List<AIGroupEntity>> = dao.observeGroups()
    fun observeTemplates(): Flow<List<AIGroupEntity>> = dao.observeTemplates()
    fun observeGroup(id: String) = dao.observeGroup(id)
    fun observeRoles(): Flow<List<AIGroupRoleEntity>> = dao.observeRoles()
    suspend fun group(id: String) = dao.group(id)
    suspend fun members(id: String) = dao.members(id)

    suspend fun allRoles(): List<CouncilRole> = Roles.all + dao.roles().map { CouncilRole(it.id, it.name, it.instructions, it.canWriteFiles, builtin = false) }
    suspend fun role(id: String): CouncilRole = allRoles().firstOrNull { it.id == id } ?: Roles.GENERALIST
    suspend fun saveRole(r: CouncilRole) = dao.upsertRole(AIGroupRoleEntity(r.id, r.name, r.instructions, r.canWriteFiles))
    suspend fun deleteRole(id: String) = dao.deleteRole(id)

    suspend fun createFromTemplate(t: CouncilTemplate): String {
        val now = System.currentTimeMillis()
        val g = AIGroupEntity(UUID.randomUUID().toString(), t.name, t.description, t.icon, t.mode.name, CouncilJson.encode(CouncilConfig()), t.instructions, null, false, now, now)
        dao.upsertGroup(g)
        val members = t.roleIds.mapIndexed { i, r -> AIGroupMemberEntity(UUID.randomUUID().toString(), g.id, "", "", r, i, true, isLead = i == 0 && r == "lead_architect") }
        dao.upsertMembers(members)
        return g.id
    }

    suspend fun saveGroup(g: AIGroupEntity, members: List<AIGroupMemberEntity>) {
        dao.upsertGroup(g.copy(updatedAt = System.currentTimeMillis()))
        dao.deleteMembers(g.id)
        dao.upsertMembers(members.mapIndexed { i, m -> m.copy(groupId = g.id, position = i) })
    }

    suspend fun deleteGroup(id: String) = dao.deleteGroup(id)
    suspend fun saveGroupOnly(g: AIGroupEntity) = dao.upsertGroup(g.copy(updatedAt = System.currentTimeMillis()))
    suspend fun saveMember(m: AIGroupMemberEntity) = dao.upsertMembers(listOf(m))
    suspend fun removeMember(id: String) = dao.deleteMember(id)
    suspend fun newGroup(): String { val id = createFromTemplate(CouncilTemplates.all.last()); return id }

    /** Saves the group's models, roles, mode and limits as a reusable template. */
    suspend fun saveAsTemplate(groupId: String, name: String): String? {
        val g = dao.group(groupId) ?: return null
        val now = System.currentTimeMillis()
        val t = g.copy(id = UUID.randomUUID().toString(), name = name.ifBlank { g.name + " template" }, isTemplate = true, createdAt = now, updatedAt = now)
        dao.upsertGroup(t)
        dao.upsertMembers(dao.members(groupId).map { it.copy(id = UUID.randomUUID().toString(), groupId = t.id) })
        return t.id
    }

    suspend fun createFromSavedTemplate(templateId: String): String? {
        val t = dao.group(templateId) ?: return null
        val now = System.currentTimeMillis()
        val g = t.copy(id = UUID.randomUUID().toString(), isTemplate = false, createdAt = now, updatedAt = now)
        dao.upsertGroup(g)
        dao.upsertMembers(dao.members(templateId).map { it.copy(id = UUID.randomUUID().toString(), groupId = g.id) })
        return g.id
    }

    fun observeMemberViews(groupId: String): Flow<List<MemberView>> =
        combine(dao.observeMembers(groupId), providers.observeProviders(), dao.observeRoles()) { m, p, r -> Triple(m, p, r) }.map { (members, provs, customRoles) ->
            members.map { view(it, provs.firstOrNull { p -> p.id == it.providerId }, customRoles) }
        }

    private suspend fun view(m: AIGroupMemberEntity, p: ProviderEntity?, customRoles: List<AIGroupRoleEntity>): MemberView {
        val model = if (p != null && m.modelId.isNotBlank()) providers.model(p.id, m.modelId) else null
        val roleName = Roles.byId(m.roleId)?.name ?: customRoles.firstOrNull { it.id == m.roleId }?.name ?: m.roleId
        val conn = when {
            m.providerId.isBlank() -> "No model chosen yet"
            p == null -> "Account was deleted"
            !p.enabled -> "Account disabled"
            !providers.hasKey(p.id) -> "No API key stored"
            p.lastTestAt == null -> "Not tested yet"
            p.lastTestOk == true && p.lastTestVerified == true -> "Connected (key verified)"
            p.lastTestOk == true -> "Reachable (key not verified)"
            else -> "Last test failed"
        }
        val ok: Boolean? = when { p == null || !p.enabled || m.providerId.isBlank() -> false; p.lastTestAt == null -> null; else -> p.lastTestOk }
        return MemberView(m, p?.name ?: "-", p?.enabled == true, p == null && m.providerId.isNotBlank(), model?.displayName ?: m.modelId.ifBlank { "-" }, model?.contextWindow,
            model?.tools ?: "UNKNOWN", model?.vision ?: "UNKNOWN", conn, ok, p?.let { providers.hasKey(it.id) } == true, roleName)
    }

    /** Real connection tests for every enabled member's account, in parallel. Results are saved on the account like Test Connection. */
    suspend fun checkAvailability(groupId: String): Map<String, String> = coroutineScope {
        val members = dao.members(groupId).filter { it.enabled && it.providerId.isNotBlank() }
        members.groupBy { it.providerId }.map { (pid, ms) ->
            async {
                val cfg = providers.config(pid)
                val model = ms.first().modelId.ifBlank { null }
                if (cfg == null) ms.map { it.id to "Account not found" }
                else {
                    val r = providers.test(cfg, model)
                    providers.saveTestResult(pid, r)
                    val text = if (r.ok) (if (r.authVerified) "Connected, key verified" else "Reachable, key not verified") else (r.error?.userMessage ?: "Failed")
                    ms.map { it.id to text }
                }
            }
        }.flatMap { it.await() }.toMap()
    }

    /** Builds the participants the orchestrator needs. Credentials are attached here and nowhere else. */
    suspend fun participants(groupId: String): List<Participant> {
        val roles = allRoles()
        return dao.members(groupId).map { m ->
            val p = if (m.providerId.isBlank()) null else providers.provider(m.providerId)
            val cfg = if (p != null) providers.config(p.id) else null
            val model = if (p != null && m.modelId.isNotBlank()) providers.model(p.id, m.modelId) else null
            val usable = m.enabled && p != null && p.enabled && cfg != null && m.modelId.isNotBlank()
            val pricing = when {
                m.priceInPerM != null && m.priceOutPerM != null -> Pricing(m.priceInPerM, m.priceOutPerM)
                model?.promptPricePerMTok != null && model.completionPricePerMTok != null -> Pricing(model.promptPricePerMTok, model.completionPricePerMTok)
                else -> null
            }
            val role = roles.firstOrNull { it.id == m.roleId } ?: Roles.GENERALIST
            Participant(m.id, "${model?.displayName ?: m.modelId.ifBlank { "(no model)" }} · ${p?.name ?: "(no account)"}",
                cfg ?: ProviderConfig("none", "none", Protocols.OPENAI, "https://invalid.local", ""), m.modelId, role, usable, pricing, model?.contextWindow)
        }
    }
}
