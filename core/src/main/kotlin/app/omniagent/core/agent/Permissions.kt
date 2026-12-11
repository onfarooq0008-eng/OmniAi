package app.omniagent.core.agent

import java.util.concurrent.ConcurrentHashMap

/** User choices for one tool. null fields mean "use the tool's default". */
data class ToolSetting(val enabled: Boolean? = null, val policy: ToolPolicy? = null)

/** Synchronous snapshot of the user's tool permissions (the app keeps it in sync with the database). */
interface PermissionStore {
    fun setting(toolName: String): ToolSetting?
}

class MapPermissionStore(initial: Map<String, ToolSetting> = emptyMap()) : PermissionStore {
    private val map = ConcurrentHashMap<String, ToolSetting>(initial)
    override fun setting(toolName: String): ToolSetting? = map[toolName]
    fun set(toolName: String, setting: ToolSetting) { map[toolName] = setting }
    fun clear(toolName: String) { map.remove(toolName) }
    fun replaceAll(all: Map<String, ToolSetting>) { map.clear(); map.putAll(all) }
}

enum class ApprovalDecision { ALLOW_ONCE, ALLOW_FOR_TASK, DENY }

data class ApprovalRequest(
    val taskId: String,
    val callId: String,
    val toolName: String,
    val title: String,
    val risk: ToolRisk,
    /** What exactly will happen, e.g. "Commit 3 files to octo/site on branch main". */
    val summary: String,
    /** Pretty-printed arguments (secrets redacted, long values clipped). */
    val argsPreview: String,
    /** The task has read untrusted content (web, repository, MCP): approve with extra care. */
    val tainted: Boolean,
    val canGrantForTask: Boolean,
    val destructive: Boolean,
)

fun interface Approver {
    suspend fun request(request: ApprovalRequest): ApprovalDecision
}

sealed class Gate {
    object Run : Gate()
    data class Ask(val reason: String) : Gate()
    data class Deny(val reason: String) : Gate()
}

object PermissionResolver {
    fun isEnabled(meta: ToolMeta, setting: ToolSetting?): Boolean = setting?.enabled ?: meta.defaultEnabled

    fun effectivePolicy(meta: ToolMeta, setting: ToolSetting?): ToolPolicy {
        val p = setting?.policy ?: meta.defaultPolicy
        return if (p == ToolPolicy.ALLOW && !meta.canAutoApprove) ToolPolicy.ASK else p
    }

    /**
     * Decides whether a call may run now.
     * - Disabled or DENY tools never run.
     * - EXTERNAL tools (and destructive ones) need fresh approval once the task has read untrusted content.
     */
    fun gate(meta: ToolMeta, setting: ToolSetting?, grantedForTask: Boolean, tainted: Boolean): Gate {
        if (!isEnabled(meta, setting)) return Gate.Deny("The tool '${meta.name}' is disabled in Tool permissions.")
        val policy = effectivePolicy(meta, setting)
        val needsFreshApproval = tainted && (meta.risk == ToolRisk.EXTERNAL || meta.destructive)
        return when (policy) {
            ToolPolicy.DENY -> Gate.Deny("The tool '${meta.name}' is blocked in Tool permissions.")
            ToolPolicy.ALLOW -> if (needsFreshApproval) Gate.Ask("This task has read untrusted content, so this action needs your approval.") else Gate.Run
            ToolPolicy.ASK -> if (grantedForTask && !needsFreshApproval) Gate.Run else Gate.Ask(if (needsFreshApproval && tainted) "This task has read untrusted content, so this action needs your approval." else "This action needs your approval.")
        }
    }
}
