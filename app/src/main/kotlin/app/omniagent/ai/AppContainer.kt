package app.omniagent.ai

import android.content.Context
import app.omniagent.ai.agent.AgentRunner
import app.omniagent.ai.agent.AppPermissionStore
import app.omniagent.ai.agent.CouncilRunner
import app.omniagent.ai.data.db.AppDatabase
import app.omniagent.ai.data.net.OkHttpTransport
import app.omniagent.ai.data.prefs.SettingsStore
import app.omniagent.ai.data.repo.ChatRepository
import app.omniagent.ai.data.repo.ConnectorRepository
import app.omniagent.ai.data.repo.CouncilRepository
import app.omniagent.ai.data.repo.ProjectRepository
import app.omniagent.ai.data.repo.ProviderRepository
import app.omniagent.ai.data.security.CredentialStore
import app.omniagent.core.http.HttpTransport
import app.omniagent.core.http.RedirectFollowingTransport
import app.omniagent.core.provider.ProviderRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Manual dependency injection: one instance for the whole process. */
class AppContainer(context: Context) {
    val appContext: Context = context.applicationContext
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val db: AppDatabase = AppDatabase.create(appContext)
    val creds = CredentialStore(appContext)
    val settings = SettingsStore(appContext)
    val http: HttpTransport = RedirectFollowingTransport(OkHttpTransport())
    val permissions = AppPermissionStore(db, scope)

    val providers = ProviderRepository(db, creds, http, ProviderRegistry())
    val chats = ChatRepository(appContext, db)
    val projects = ProjectRepository(appContext, db)
    val connectors = ConnectorRepository(db, creds, settings, http)
    val council = CouncilRepository(db, providers)
    val councilRunner = CouncilRunner(scope, db, council, projects, connectors, providers.registry, http)
    val runner = AgentRunner(scope, db, chats, projects, providers, connectors, settings, permissions, creds, http)

    init {
        // A task that was running when the process died can never finish: say so instead of showing it as running forever.
        scope.launch { db.tasks().failStale(System.currentTimeMillis()); db.council().markInterrupted(System.currentTimeMillis()) }
    }

    /** Deletes everything the app stores: chats, projects, keys, tokens, settings. */
    suspend fun deleteAllData() {
        chats.deleteAll()
        projects.deleteAll()
        connectors.deleteAll()
        db.providers().all().forEach { providers.delete(it.id) }
        db.council().deleteAllExecutions(); db.council().deleteAllBudgets(); db.council().deleteAllContributions(); db.council().deleteAllVotes()
        db.council().deleteAllRounds(); db.council().deleteAllMessages(); db.council().deleteAllDiscussions(); db.council().deleteAllTasks()
        db.council().deleteAllGroups(); db.council().deleteAllRoles()
        db.permissions().deleteAll()
        db.tasks().deleteAllRuns(); db.tasks().deleteAllTasks()
        db.usage().deleteAll()
        creds.clearAll()
        settings.clearAll()
    }
}
