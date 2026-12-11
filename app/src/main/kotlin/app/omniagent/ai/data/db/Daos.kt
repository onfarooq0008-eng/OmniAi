package app.omniagent.ai.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface ConversationDao {
    @Query("SELECT * FROM conversations WHERE archived = 0 AND (:projectId IS NULL OR projectId = :projectId) ORDER BY pinned DESC, updatedAt DESC")
    fun observeActive(projectId: String?): Flow<List<ConversationEntity>>

    @Query("SELECT * FROM conversations WHERE archived = 1 ORDER BY updatedAt DESC")
    fun observeArchived(): Flow<List<ConversationEntity>>

    @Query("""SELECT DISTINCT c.* FROM conversations c LEFT JOIN messages m ON m.conversationId = c.id
        WHERE c.title LIKE '%' || :q || '%' OR m.text LIKE '%' || :q || '%' ORDER BY c.updatedAt DESC LIMIT 100""")
    suspend fun search(q: String): List<ConversationEntity>

    @Query("SELECT * FROM conversations WHERE id = :id") suspend fun get(id: String): ConversationEntity?
    @Query("SELECT * FROM conversations WHERE id = :id") fun observe(id: String): Flow<ConversationEntity?>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsert(c: ConversationEntity)
    @Query("UPDATE conversations SET title = :title, updatedAt = :now WHERE id = :id") suspend fun rename(id: String, title: String, now: Long)
    @Query("UPDATE conversations SET pinned = :pinned WHERE id = :id") suspend fun setPinned(id: String, pinned: Boolean)
    @Query("UPDATE conversations SET archived = :archived WHERE id = :id") suspend fun setArchived(id: String, archived: Boolean)
    @Query("UPDATE conversations SET providerId = :providerId, modelId = :modelId WHERE id = :id") suspend fun setModel(id: String, providerId: String?, modelId: String?)
    @Query("UPDATE conversations SET projectId = :projectId WHERE id = :id") suspend fun setProject(id: String, projectId: String?)
    @Query("UPDATE conversations SET agentMode = :agent WHERE id = :id") suspend fun setAgentMode(id: String, agent: Boolean)
    @Query("UPDATE conversations SET draft = :draft WHERE id = :id") suspend fun setDraft(id: String, draft: String)
    @Query("UPDATE conversations SET updatedAt = :now WHERE id = :id") suspend fun touch(id: String, now: Long)
    @Query("DELETE FROM conversations WHERE id = :id") suspend fun delete(id: String)
    @Query("DELETE FROM conversations") suspend fun deleteAll()
    @Query("SELECT COUNT(*) FROM conversations") suspend fun count(): Int
}

@Dao
interface MessageDao {
    @Query("SELECT * FROM messages WHERE conversationId = :cid ORDER BY id ASC") fun observe(cid: String): Flow<List<MessageEntity>>
    @Query("SELECT * FROM messages WHERE conversationId = :cid ORDER BY id ASC") suspend fun all(cid: String): List<MessageEntity>
    @Insert suspend fun insert(m: MessageEntity): Long
    @Update suspend fun update(m: MessageEntity)
    @Query("DELETE FROM messages WHERE id = :id") suspend fun delete(id: Long)
    @Query("DELETE FROM messages WHERE conversationId = :cid AND id >= :fromId") suspend fun deleteFrom(cid: String, fromId: Long)
    @Query("SELECT * FROM messages WHERE id = :id") suspend fun get(id: Long): MessageEntity?
    @Query("SELECT COUNT(*) FROM messages") suspend fun count(): Int
}

@Dao
interface ProviderDao {
    @Query("SELECT * FROM providers ORDER BY isDefault DESC, createdAt ASC") fun observeAll(): Flow<List<ProviderEntity>>
    @Query("SELECT * FROM providers ORDER BY isDefault DESC, createdAt ASC") suspend fun all(): List<ProviderEntity>
    @Query("SELECT * FROM providers WHERE id = :id") suspend fun get(id: String): ProviderEntity?
    @Query("SELECT * FROM providers WHERE id = :id") fun observe(id: String): Flow<ProviderEntity?>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsert(p: ProviderEntity)
    @Query("DELETE FROM providers WHERE id = :id") suspend fun delete(id: String)
    @Query("UPDATE providers SET isDefault = (id = :id)") suspend fun setDefault(id: String)
    @Query("UPDATE providers SET defaultModelId = :modelId WHERE id = :id") suspend fun setDefaultModel(id: String, modelId: String?)
    @Query("UPDATE providers SET enabled = :enabled WHERE id = :id") suspend fun setEnabled(id: String, enabled: Boolean)
    @Query("UPDATE providers SET lastTestOk = :ok, lastTestVerified = :verified, lastTestAt = :at, lastTestSummary = :summary WHERE id = :id")
    suspend fun saveTest(id: String, ok: Boolean, verified: Boolean, at: Long, summary: String)
}

@Dao
interface ModelDao {
    @Query("SELECT * FROM models WHERE providerId = :pid ORDER BY favorite DESC, displayName COLLATE NOCASE ASC") fun observe(pid: String): Flow<List<ModelEntity>>
    @Query("SELECT * FROM models WHERE providerId = :pid") suspend fun all(pid: String): List<ModelEntity>
    @Query("SELECT * FROM models WHERE providerId = :pid AND modelId = :mid") suspend fun get(pid: String, mid: String): ModelEntity?
    @Query("SELECT * FROM models WHERE lastUsedAt IS NOT NULL ORDER BY lastUsedAt DESC LIMIT 8") fun observeRecents(): Flow<List<ModelEntity>>
    @Query("SELECT * FROM models WHERE favorite = 1") fun observeFavorites(): Flow<List<ModelEntity>>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsertAll(models: List<ModelEntity>)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsert(model: ModelEntity)
    @Query("DELETE FROM models WHERE providerId = :pid AND manuallyAdded = 0") suspend fun deleteFetched(pid: String)
    @Query("DELETE FROM models WHERE providerId = :pid") suspend fun deleteAll(pid: String)
    @Query("UPDATE models SET favorite = :fav WHERE providerId = :pid AND modelId = :mid") suspend fun setFavorite(pid: String, mid: String, fav: Boolean)
    @Query("UPDATE models SET lastUsedAt = :at WHERE providerId = :pid AND modelId = :mid") suspend fun markUsed(pid: String, mid: String, at: Long)
}

@Dao
interface ProjectDao {
    @Query("SELECT * FROM projects ORDER BY updatedAt DESC") fun observeAll(): Flow<List<ProjectEntity>>
    @Query("SELECT * FROM projects ORDER BY updatedAt DESC") suspend fun all(): List<ProjectEntity>
    @Query("SELECT * FROM projects WHERE id = :id") suspend fun get(id: String): ProjectEntity?
    @Query("SELECT * FROM projects WHERE id = :id") fun observe(id: String): Flow<ProjectEntity?>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsert(p: ProjectEntity)
    @Query("UPDATE projects SET updatedAt = :now WHERE id = :id") suspend fun touch(id: String, now: Long)
    @Query("DELETE FROM projects WHERE id = :id") suspend fun delete(id: String)
    @Query("DELETE FROM projects") suspend fun deleteAll()

    @Query("SELECT * FROM project_files WHERE projectId = :pid ORDER BY updatedAt DESC") fun observeFiles(pid: String): Flow<List<ProjectFileEntity>>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsertFile(f: ProjectFileEntity)
    @Query("DELETE FROM project_files WHERE projectId = :pid AND (path = :path OR path LIKE :path || '/%')") suspend fun deleteFile(pid: String, path: String)
    @Query("DELETE FROM project_files WHERE projectId = :pid") suspend fun deleteFiles(pid: String)

    @Insert suspend fun insertVersion(v: FileVersionEntity): Long
    @Query("SELECT * FROM file_versions WHERE projectId = :pid AND path = :path ORDER BY id DESC LIMIT 100") fun observeVersions(pid: String, path: String): Flow<List<FileVersionEntity>>
    @Query("SELECT * FROM file_versions WHERE id = :id") suspend fun version(id: Long): FileVersionEntity?
    @Query("DELETE FROM file_versions WHERE projectId = :pid") suspend fun deleteVersions(pid: String)
    @Query("UPDATE file_versions SET path = :to WHERE projectId = :pid AND path = :from") suspend fun moveVersions(pid: String, from: String, to: String)
    /** Keep history bounded: only the newest N versions of a file stay. */
    @Query("DELETE FROM file_versions WHERE projectId = :pid AND path = :path AND id NOT IN (SELECT id FROM file_versions WHERE projectId = :pid AND path = :path ORDER BY id DESC LIMIT :keep)")
    suspend fun trimVersions(pid: String, path: String, keep: Int)

    @Query("SELECT * FROM artifacts WHERE projectId = :pid ORDER BY createdAt DESC") fun observeArtifacts(pid: String): Flow<List<ArtifactEntity>>
    @Insert suspend fun insertArtifact(a: ArtifactEntity): Long
    @Query("SELECT COUNT(*) FROM artifacts WHERE projectId = :pid AND path = :path") suspend fun artifactCount(pid: String, path: String): Int
    @Query("DELETE FROM artifacts WHERE projectId = :pid") suspend fun deleteArtifacts(pid: String)
}

@Dao
interface ConnectorDao {
    @Query("SELECT * FROM connectors ORDER BY createdAt ASC") fun observeAll(): Flow<List<ConnectorEntity>>
    @Query("SELECT * FROM connectors ORDER BY createdAt ASC") suspend fun all(): List<ConnectorEntity>
    @Query("SELECT * FROM connectors WHERE id = :id") suspend fun get(id: String): ConnectorEntity?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsert(c: ConnectorEntity)
    @Query("DELETE FROM connectors WHERE id = :id") suspend fun delete(id: String)
    @Query("DELETE FROM connectors") suspend fun deleteAll()
}

@Dao
interface PermissionDao {
    @Query("SELECT * FROM tool_permissions") fun observeAll(): Flow<List<ToolPermissionEntity>>
    @Query("SELECT * FROM tool_permissions") suspend fun all(): List<ToolPermissionEntity>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsert(p: ToolPermissionEntity)
    @Query("DELETE FROM tool_permissions WHERE toolName = :name") suspend fun delete(name: String)
    @Query("DELETE FROM tool_permissions") suspend fun deleteAll()
}

@Dao
interface TaskDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsertTask(t: AgentTaskEntity)
    @Query("SELECT * FROM agent_tasks ORDER BY startedAt DESC LIMIT 200") fun observeTasks(): Flow<List<AgentTaskEntity>>
    @Query("SELECT * FROM agent_tasks WHERE projectId = :pid ORDER BY startedAt DESC LIMIT 100") fun observeProjectTasks(pid: String): Flow<List<AgentTaskEntity>>
    @Query("SELECT * FROM agent_tasks WHERE id = :id") suspend fun task(id: String): AgentTaskEntity?
    @Query("UPDATE agent_tasks SET status = 'FAILED', errorMessage = 'The app was closed while this task was running.', finishedAt = :now WHERE status = 'RUNNING'")
    suspend fun failStale(now: Long)
    @Query("DELETE FROM agent_tasks") suspend fun deleteAllTasks()

    @Insert suspend fun insertRun(r: ToolRunEntity): Long
    @Update suspend fun updateRun(r: ToolRunEntity)
    @Query("SELECT * FROM tool_runs WHERE taskId = :taskId AND callId = :callId LIMIT 1") suspend fun run(taskId: String, callId: String): ToolRunEntity?
    @Query("SELECT * FROM tool_runs WHERE taskId = :taskId ORDER BY id ASC") fun observeRuns(taskId: String): Flow<List<ToolRunEntity>>
    @Query("SELECT * FROM tool_runs ORDER BY id DESC LIMIT 300") fun observeRecentRuns(): Flow<List<ToolRunEntity>>
    @Query("DELETE FROM tool_runs") suspend fun deleteAllRuns()
}

data class UsageTotals(val promptTokens: Long?, val completionTokens: Long?, val totalTokens: Long?, val costUsd: Double?, val requests: Int)
data class UsageByModel(val providerId: String, val modelId: String, val promptTokens: Long?, val completionTokens: Long?, val costUsd: Double?, val requests: Int)

@Dao
interface UsageDao {
    @Insert suspend fun insert(u: UsageEntity): Long
    @Query("SELECT SUM(promptTokens) AS promptTokens, SUM(completionTokens) AS completionTokens, SUM(totalTokens) AS totalTokens, SUM(costUsd) AS costUsd, COUNT(*) AS requests FROM usage WHERE createdAt >= :since")
    fun observeTotals(since: Long): Flow<UsageTotals>
    @Query("SELECT providerId, modelId, SUM(promptTokens) AS promptTokens, SUM(completionTokens) AS completionTokens, SUM(costUsd) AS costUsd, COUNT(*) AS requests FROM usage WHERE createdAt >= :since GROUP BY providerId, modelId ORDER BY requests DESC")
    fun observeByModel(since: Long): Flow<List<UsageByModel>>
    @Query("DELETE FROM usage") suspend fun deleteAll()
}


@Dao
interface CouncilDao {
    // groups
    @Query("SELECT * FROM ai_groups WHERE isTemplate = 0 ORDER BY updatedAt DESC") fun observeGroups(): Flow<List<AIGroupEntity>>
    @Query("SELECT * FROM ai_groups WHERE isTemplate = 1 ORDER BY updatedAt DESC") fun observeTemplates(): Flow<List<AIGroupEntity>>
    @Query("SELECT * FROM ai_groups WHERE id = :id") suspend fun group(id: String): AIGroupEntity?
    @Query("SELECT * FROM ai_groups WHERE id = :id") fun observeGroup(id: String): Flow<AIGroupEntity?>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsertGroup(g: AIGroupEntity)
    @Query("DELETE FROM ai_groups WHERE id = :id") suspend fun deleteGroup(id: String)
    @Query("SELECT * FROM ai_group_members WHERE groupId = :gid ORDER BY position ASC") suspend fun members(gid: String): List<AIGroupMemberEntity>
    @Query("SELECT * FROM ai_group_members WHERE groupId = :gid ORDER BY position ASC") fun observeMembers(gid: String): Flow<List<AIGroupMemberEntity>>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsertMembers(m: List<AIGroupMemberEntity>)
    @Query("DELETE FROM ai_group_members WHERE groupId = :gid") suspend fun deleteMembers(gid: String)
    @Query("DELETE FROM ai_group_members WHERE id = :id") suspend fun deleteMember(id: String)
    @Query("SELECT * FROM ai_group_roles ORDER BY name COLLATE NOCASE") fun observeRoles(): Flow<List<AIGroupRoleEntity>>
    @Query("SELECT * FROM ai_group_roles") suspend fun roles(): List<AIGroupRoleEntity>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsertRole(r: AIGroupRoleEntity)
    @Query("DELETE FROM ai_group_roles WHERE id = :id") suspend fun deleteRole(id: String)

    // tasks
    @Query("SELECT * FROM group_tasks WHERE groupId = :gid ORDER BY startedAt DESC") fun observeTasks(gid: String): Flow<List<GroupTaskEntity>>
    @Query("SELECT * FROM group_tasks WHERE id = :id") suspend fun task(id: String): GroupTaskEntity?
    @Query("SELECT * FROM group_tasks WHERE id = :id") fun observeTask(id: String): Flow<GroupTaskEntity?>
    @Query("SELECT * FROM group_tasks ORDER BY startedAt DESC LIMIT :n") fun observeRecentTasks(n: Int): Flow<List<GroupTaskEntity>>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsertTask(t: GroupTaskEntity)
    @Query("UPDATE group_tasks SET status = 'INTERRUPTED', error = 'The app was closed while this task was running.', finishedAt = :now WHERE status = 'RUNNING'") suspend fun markInterrupted(now: Long)
    @Query("DELETE FROM group_tasks WHERE id = :id") suspend fun deleteTask(id: String)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsertDiscussion(d: GroupDiscussionEntity)

    // content
    @Insert suspend fun insertMessage(m: GroupMessageEntity): Long
    @Query("SELECT * FROM group_messages WHERE taskId = :tid ORDER BY createdAt") suspend fun messages(tid: String): List<GroupMessageEntity>
    @Insert suspend fun insertRound(r: GroupRoundEntity): Long
    @Query("SELECT * FROM group_rounds WHERE taskId = :tid ORDER BY stageIndex") fun observeRounds(tid: String): Flow<List<GroupRoundEntity>>
    @Insert suspend fun insertVote(v: GroupVoteEntity): Long
    @Query("SELECT * FROM group_votes WHERE taskId = :tid") fun observeVotes(tid: String): Flow<List<GroupVoteEntity>>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsertContribution(c: GroupContributionEntity)
    @Query("SELECT * FROM group_contributions WHERE taskId = :tid ORDER BY seq") fun observeContributions(tid: String): Flow<List<GroupContributionEntity>>
    @Query("SELECT * FROM group_contributions WHERE taskId = :tid ORDER BY seq") suspend fun contributions(tid: String): List<GroupContributionEntity>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsertBudget(b: GroupBudgetEntity)
    @Query("SELECT * FROM group_budgets WHERE taskId = :tid") fun observeBudget(tid: String): Flow<GroupBudgetEntity?>
    @Insert suspend fun insertExecution(e: GroupExecutionEntity): Long
    @Query("SELECT * FROM group_executions WHERE taskId = :tid ORDER BY id") fun observeExecutions(tid: String): Flow<List<GroupExecutionEntity>>
    @Query("SELECT * FROM group_executions WHERE taskId = :tid AND kind = 'RESEARCH' ORDER BY id") suspend fun researchRows(tid: String): List<GroupExecutionEntity>

    @Query("DELETE FROM group_executions") suspend fun deleteAllExecutions()
    @Query("DELETE FROM group_budgets") suspend fun deleteAllBudgets()
    @Query("DELETE FROM group_contributions") suspend fun deleteAllContributions()
    @Query("DELETE FROM group_votes") suspend fun deleteAllVotes()
    @Query("DELETE FROM group_rounds") suspend fun deleteAllRounds()
    @Query("DELETE FROM group_messages") suspend fun deleteAllMessages()
    @Query("DELETE FROM group_discussions") suspend fun deleteAllDiscussions()
    @Query("DELETE FROM group_tasks") suspend fun deleteAllTasks()
    @Query("DELETE FROM ai_groups") suspend fun deleteAllGroups()
    @Query("DELETE FROM ai_group_roles") suspend fun deleteAllRoles()
}
