package app.omniagent.ai.agent

import app.omniagent.ai.data.db.AppDatabase
import app.omniagent.ai.data.db.ToolPermissionEntity
import app.omniagent.core.agent.PermissionStore
import app.omniagent.core.agent.ToolPolicy
import app.omniagent.core.agent.ToolSetting
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** Synchronous view of the tool-permission table for the agent engine; writes go to Room and flow back. */
class AppPermissionStore(private val db: AppDatabase, private val scope: CoroutineScope) : PermissionStore {
    private val state = MutableStateFlow<Map<String, ToolSetting>>(emptyMap())
    val settings: StateFlow<Map<String, ToolSetting>> = state

    init {
        scope.launch {
            db.permissions().observeAll().collect { rows ->
                state.value = rows.associate { r -> r.toolName to ToolSetting(r.enabled, r.policy?.let { p -> runCatching { ToolPolicy.valueOf(p) }.getOrNull() }) }
            }
        }
    }

    override fun setting(toolName: String): ToolSetting? = state.value[toolName]

    fun set(toolName: String, enabled: Boolean?, policy: ToolPolicy?) {
        scope.launch {
            if (enabled == null && policy == null) db.permissions().delete(toolName)
            else db.permissions().upsert(ToolPermissionEntity(toolName, enabled, policy?.name))
        }
    }

    fun resetAll() { scope.launch { db.permissions().deleteAll() } }
}
