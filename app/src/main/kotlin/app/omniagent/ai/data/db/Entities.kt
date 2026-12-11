package app.omniagent.ai.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "conversations", indices = [Index("projectId"), Index("updatedAt")])
data class ConversationEntity(
    @PrimaryKey val id: String,
    val title: String,
    val projectId: String? = null,
    val providerId: String? = null,
    val modelId: String? = null,
    val agentMode: Boolean = true,
    val pinned: Boolean = false,
    val archived: Boolean = false,
    val draft: String = "",
    val createdAt: Long,
    val updatedAt: Long,
)

@Entity(
    tableName = "messages",
    foreignKeys = [ForeignKey(entity = ConversationEntity::class, parentColumns = ["id"], childColumns = ["conversationId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("conversationId")],
)
data class MessageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val conversationId: String,
    /** system, user, assistant, tool */
    val role: String,
    val text: String,
    val reasoning: String? = null,
    val toolCallsJson: String? = null,
    val toolCallId: String? = null,
    val toolName: String? = null,
    val isError: Boolean = false,
    /** JSON array of {name, kind, path?, notice?} describing attachments (files live in app-private storage). */
    val attachmentsJson: String? = null,
    val modelId: String? = null,
    /** Visible-to-user error/notice attached to this message (e.g. a failed generation). */
    val errorText: String? = null,
    val createdAt: Long,
)

@Entity(tableName = "providers")
data class ProviderEntity(
    @PrimaryKey val id: String,
    val presetKey: String,
    val name: String,
    val protocol: String,
    val baseUrl: String,
    val authHeader: String,
    val authScheme: String,
    val extraHeadersJson: String? = null,
    val extraBodyJson: String? = null,
    val chatPath: String? = null,
    val modelsPath: String? = null,
    val maxTokensParam: String = "max_tokens",
    val streamUsage: Boolean = false,
    val keyCheckPath: String? = null,
    val modelListNeedsAuth: Boolean = false,
    val nativeDocuments: Boolean = false,
    val defaultModelId: String? = null,
    val isDefault: Boolean = false,
    val lastTestOk: Boolean? = null,
    val lastTestVerified: Boolean? = null,
    val lastTestAt: Long? = null,
    val lastTestSummary: String? = null,
    /** Disabled accounts stay stored but are never used (not in model pickers, not in councils). */
    val enabled: Boolean = true,
    val createdAt: Long,
)

@Entity(tableName = "models", primaryKeys = ["providerId", "modelId"], indices = [Index("providerId")])
data class ModelEntity(
    val providerId: String,
    val modelId: String,
    val displayName: String,
    val description: String? = null,
    val contextWindow: Int? = null,
    val maxOutputTokens: Int? = null,
    /** "YES" | "NO" | "UNKNOWN" (never guessed) */
    val tools: String = "UNKNOWN",
    val vision: String = "UNKNOWN",
    val streaming: String = "UNKNOWN",
    val isChat: Boolean = true,
    val promptPricePerMTok: Double? = null,
    val completionPricePerMTok: Double? = null,
    val favorite: Boolean = false,
    val manuallyAdded: Boolean = false,
    val lastUsedAt: Long? = null,
    val fetchedAt: Long,
)

@Entity(tableName = "projects", indices = [Index("updatedAt")])
data class ProjectEntity(
    @PrimaryKey val id: String,
    val name: String,
    val description: String = "",
    val kind: String = "OTHER",
    val githubRepo: String? = null,
    val githubBranch: String? = null,
    /** Project holds content imported from outside (ZIP, GitHub): file reads are treated as untrusted data. */
    val importedContent: Boolean = false,
    val instructions: String = "",
    val createdAt: Long,
    val updatedAt: Long,
)

/** Index of project files for badges and the explorer; file bytes live in the project's private folder. */
@Entity(tableName = "project_files", primaryKeys = ["projectId", "path"], indices = [Index("projectId")])
data class ProjectFileEntity(
    val projectId: String,
    val path: String,
    val sizeBytes: Long,
    val lastSource: String,
    val updatedAt: Long,
)

@Entity(tableName = "file_versions", indices = [Index("projectId", "path")])
data class FileVersionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val projectId: String,
    val path: String,
    /** Content BEFORE the change that created this version (null = file did not exist). */
    val content: String?,
    val source: String,
    val label: String? = null,
    val createdAt: Long,
)

@Entity(tableName = "connectors")
data class ConnectorEntity(
    @PrimaryKey val id: String,
    /** github | web_search | mcp | local_files | google_drive */
    val type: String,
    val name: String,
    val enabled: Boolean = false,
    /** Non-secret settings (URLs, provider choice, tool list snapshot). Secrets live in the credential store. */
    val configJson: String = "{}",
    val status: String = "",
    val lastCheckedAt: Long? = null,
    val createdAt: Long,
)

@Entity(tableName = "tool_permissions")
data class ToolPermissionEntity(
    @PrimaryKey val toolName: String,
    val enabled: Boolean? = null,
    /** ASK | ALLOW | DENY or null for the tool's default */
    val policy: String? = null,
)

@Entity(tableName = "agent_tasks", indices = [Index("conversationId"), Index("startedAt")])
data class AgentTaskEntity(
    @PrimaryKey val id: String,
    val conversationId: String,
    val projectId: String?,
    val title: String,
    /** RUNNING | COMPLETED | FAILED | CANCELLED | MAX_ITERATIONS */
    val status: String,
    val iterations: Int = 0,
    val errorMessage: String? = null,
    val planJson: String? = null,
    val startedAt: Long,
    val finishedAt: Long? = null,
)

@Entity(tableName = "tool_runs", indices = [Index("taskId")])
data class ToolRunEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val taskId: String,
    val callId: String,
    val toolName: String,
    val title: String,
    val risk: String,
    val summary: String,
    /** PENDING | SUCCESS | ERROR | DENIED | INVALID | TIMEOUT | UNKNOWN_TOOL */
    val outcome: String,
    val resultPreview: String = "",
    val durationMs: Long? = null,
    val createdAt: Long,
)

@Entity(tableName = "artifacts", indices = [Index("projectId")])
data class ArtifactEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val projectId: String,
    val conversationId: String? = null,
    val path: String,
    val title: String,
    /** html | markdown | image | svg | code */
    val kind: String,
    val createdAt: Long,
)

@Entity(tableName = "usage", indices = [Index("createdAt")])
data class UsageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val conversationId: String? = null,
    val providerId: String,
    val modelId: String,
    @ColumnInfo(name = "promptTokens") val promptTokens: Int? = null,
    val completionTokens: Int? = null,
    val totalTokens: Int? = null,
    /** Provider-reported or computed from a known price; null when unknown. */
    val costUsd: Double? = null,
    val createdAt: Long,
)


// ---- AI Council ------------------------------------------------------------------------------------------------------

@Entity(tableName = "ai_groups", indices = [Index("updatedAt")])
data class AIGroupEntity(
    @PrimaryKey val id: String,
    val name: String,
    val description: String = "",
    /** Emoji or short symbol shown as the group icon. */
    val icon: String = "\uD83E\uDDE0",
    /** CouncilMode name. */
    val mode: String = "ROUNDTABLE",
    /** CouncilConfig limits and switches as JSON (rounds, budgets, parallelism, connectors...). */
    val configJson: String = "{}",
    val instructions: String = "",
    val projectId: String? = null,
    /** True for user-saved reusable templates (they are not run directly). */
    val isTemplate: Boolean = false,
    val createdAt: Long,
    val updatedAt: Long,
)

@Entity(
    tableName = "ai_group_members",
    foreignKeys = [ForeignKey(entity = AIGroupEntity::class, parentColumns = ["id"], childColumns = ["groupId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("groupId")],
)
data class AIGroupMemberEntity(
    @PrimaryKey val id: String,
    val groupId: String,
    /** Account (provider connection) id; blank = a template slot that still needs a model. */
    val providerId: String,
    val modelId: String,
    /** Built-in role id or a custom role id from ai_group_roles. */
    val roleId: String,
    val position: Int = 0,
    val enabled: Boolean = true,
    val isLead: Boolean = false,
    val isModerator: Boolean = false,
    /** Optional USD per million tokens entered by the user; used for cost estimates only when the provider reports none. */
    val priceInPerM: Double? = null,
    val priceOutPerM: Double? = null,
)

@Entity(tableName = "ai_group_roles")
data class AIGroupRoleEntity(
    @PrimaryKey val id: String,
    val name: String,
    val instructions: String,
    val canWriteFiles: Boolean = false,
)

@Entity(
    tableName = "group_tasks",
    indices = [Index("groupId"), Index("startedAt")],
)
data class GroupTaskEntity(
    @PrimaryKey val id: String,
    val groupId: String,
    val projectId: String? = null,
    val prompt: String,
    /** RUNNING, COMPLETED, FAILED, BUDGET_EXHAUSTED, TIMED_OUT, NO_PARTICIPANTS, STOPPED, INTERRUPTED */
    val status: String = "RUNNING",
    val parentTaskId: String? = null,
    val resultJson: String? = null,
    val error: String? = null,
    /** Snapshot of who took part (member id, label, role, provider, model) so history survives later edits. */
    val participantsJson: String = "[]",
    val configJson: String = "{}",
    val startedAt: Long,
    val finishedAt: Long? = null,
)

@Entity(tableName = "group_discussions", indices = [Index("taskId"), Index("groupId")])
data class GroupDiscussionEntity(
    @PrimaryKey val id: String,
    val taskId: String,
    val groupId: String,
    val title: String,
    val createdAt: Long,
    val updatedAt: Long,
)

/** Messages the user sent into a running or finished discussion (to everyone or to one member). */
@Entity(tableName = "group_messages", indices = [Index("taskId")])
data class GroupMessageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val taskId: String,
    val text: String,
    val targetMemberId: String? = null,
    val createdAt: Long,
)

@Entity(tableName = "group_rounds", indices = [Index("taskId")])
data class GroupRoundEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val taskId: String,
    val stageIndex: Int,
    val round: Int,
    val kind: String,
    val title: String,
    val participantIdsJson: String,
    val startedAt: Long,
)

@Entity(tableName = "group_votes", indices = [Index("taskId")])
data class GroupVoteEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val taskId: String,
    val voterId: String,
    val voterLabel: String,
    val choice: String,
    val reason: String,
    val confidence: Double? = null,
    val blocking: Boolean = false,
    val blockingReason: String? = null,
)

@Entity(tableName = "group_contributions", indices = [Index("taskId"), Index("groupId")])
data class GroupContributionEntity(
    /** "<taskId>:<contribution id>" */
    @PrimaryKey val key: String,
    val taskId: String,
    val cid: String,
    val groupId: String,
    val participantId: String?,
    val participantLabel: String,
    val roleName: String,
    val round: Int,
    val stage: String?,
    val type: String,
    val text: String,
    val replyToJson: String = "[]",
    val filesJson: String = "[]",
    val toolOpsJson: String = "[]",
    val citationsJson: String = "[]",
    val invalidCitationsJson: String = "[]",
    val openIssuesJson: String = "[]",
    val structured: Boolean = true,
    val duplicate: Boolean = false,
    val truncated: Boolean = false,
    val position: String? = null,
    val promptTokens: Int? = null,
    val completionTokens: Int? = null,
    val costUsd: Double? = null,
    val latencyMs: Long? = null,
    val seq: Int = 0,
    val createdAt: Long,
)

@Entity(tableName = "group_budgets")
data class GroupBudgetEntity(
    @PrimaryKey val taskId: String,
    val snapshotJson: String,
    val usageJson: String,
    val updatedAt: Long,
)

/** Append-only log of what the orchestrator did: notices, stage starts, file operations, conflicts, searches, pauses. */
@Entity(tableName = "group_executions", indices = [Index("taskId")])
data class GroupExecutionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val taskId: String,
    /** NOTICE, WARNING, STAGE, STATUS, FILE, CONFLICT, RESEARCH, PAUSE, RESUME, VOTES */
    val kind: String,
    val text: String,
    val dataJson: String? = null,
    val createdAt: Long,
)
