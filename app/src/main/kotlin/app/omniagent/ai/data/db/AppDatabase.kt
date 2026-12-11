package app.omniagent.ai.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        ConversationEntity::class, MessageEntity::class, ProviderEntity::class, ModelEntity::class, ProjectEntity::class,
        ProjectFileEntity::class, FileVersionEntity::class, ConnectorEntity::class, ToolPermissionEntity::class,
        AgentTaskEntity::class, ToolRunEntity::class, ArtifactEntity::class, UsageEntity::class,
        AIGroupEntity::class, AIGroupMemberEntity::class, AIGroupRoleEntity::class, GroupTaskEntity::class, GroupDiscussionEntity::class,
        GroupMessageEntity::class, GroupRoundEntity::class, GroupVoteEntity::class, GroupContributionEntity::class, GroupBudgetEntity::class,
        GroupExecutionEntity::class,
    ],
    version = 1,
    exportSchema = false,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun conversations(): ConversationDao
    abstract fun messages(): MessageDao
    abstract fun providers(): ProviderDao
    abstract fun models(): ModelDao
    abstract fun projects(): ProjectDao
    abstract fun connectors(): ConnectorDao
    abstract fun permissions(): PermissionDao
    abstract fun tasks(): TaskDao
    abstract fun usage(): UsageDao
    abstract fun council(): CouncilDao

    companion object {
        fun create(context: Context): AppDatabase =
            Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, "omniagent.db").build()
    }
}
