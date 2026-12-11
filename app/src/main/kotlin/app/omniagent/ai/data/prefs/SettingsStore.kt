package app.omniagent.ai.data.prefs

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore(name = "omniagent_settings")

enum class ThemeMode { SYSTEM, DARK, LIGHT }

data class AppSettings(
    val theme: ThemeMode = ThemeMode.DARK,
    val onboardingDone: Boolean = false,
    val defaultAgentMode: Boolean = true,
    val maxIterations: Int = 12,
    val toolTimeoutSec: Int = 60,
    val customInstructions: String = "",
    /** brave | tavily | searxng */
    val searchProvider: String = "brave",
    val searxngUrl: String = "",
    val githubClientId: String = "",
    val githubLogin: String = "",
    val githubScopes: String = "",
    val temperature: String = "",
    val maxOutputTokens: Int = 0,
    val toolMode: String = "AUTO",
)

/** Non-secret preferences. Secrets are in CredentialStore, never here. */
class SettingsStore(private val context: Context) {
    private object K {
        val theme = stringPreferencesKey("theme")
        val onboarding = booleanPreferencesKey("onboarding_done")
        val agentMode = booleanPreferencesKey("default_agent_mode")
        val maxIter = intPreferencesKey("max_iterations")
        val toolTimeout = intPreferencesKey("tool_timeout_sec")
        val instructions = stringPreferencesKey("custom_instructions")
        val searchProvider = stringPreferencesKey("search_provider")
        val searxng = stringPreferencesKey("searxng_url")
        val ghClient = stringPreferencesKey("github_client_id")
        val ghLogin = stringPreferencesKey("github_login")
        val ghScopes = stringPreferencesKey("github_scopes")
        val temperature = stringPreferencesKey("temperature")
        val maxOut = intPreferencesKey("max_output_tokens")
        val toolMode = stringPreferencesKey("tool_mode")
    }

    private fun Preferences.toSettings() = AppSettings(
        theme = this[K.theme]?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() } ?: ThemeMode.DARK,
        onboardingDone = this[K.onboarding] ?: false,
        defaultAgentMode = this[K.agentMode] ?: true,
        maxIterations = this[K.maxIter] ?: 12,
        toolTimeoutSec = this[K.toolTimeout] ?: 60,
        customInstructions = this[K.instructions] ?: "",
        searchProvider = this[K.searchProvider] ?: "brave",
        searxngUrl = this[K.searxng] ?: "",
        githubClientId = this[K.ghClient] ?: "",
        githubLogin = this[K.ghLogin] ?: "",
        githubScopes = this[K.ghScopes] ?: "",
        temperature = this[K.temperature] ?: "",
        maxOutputTokens = this[K.maxOut] ?: 0,
        toolMode = this[K.toolMode] ?: "AUTO",
    )

    val settings: Flow<AppSettings> = context.dataStore.data.map { it.toSettings() }

    suspend fun current(): AppSettings = settings.first()

    private suspend fun <T> edit(block: (androidx.datastore.preferences.core.MutablePreferences) -> T) { context.dataStore.edit { block(it) } }

    suspend fun setTheme(v: ThemeMode) = edit { it[K.theme] = v.name }
    suspend fun setOnboardingDone(v: Boolean) = edit { it[K.onboarding] = v }
    suspend fun setDefaultAgentMode(v: Boolean) = edit { it[K.agentMode] = v }
    suspend fun setMaxIterations(v: Int) = edit { it[K.maxIter] = v.coerceIn(1, 40) }
    suspend fun setToolTimeoutSec(v: Int) = edit { it[K.toolTimeout] = v.coerceIn(5, 600) }
    suspend fun setCustomInstructions(v: String) = edit { it[K.instructions] = v.take(4000) }
    suspend fun setSearchProvider(v: String) = edit { it[K.searchProvider] = v }
    suspend fun setSearxngUrl(v: String) = edit { it[K.searxng] = v.trim() }
    suspend fun setGithubClientId(v: String) = edit { it[K.ghClient] = v.trim() }
    suspend fun setGithubAccount(login: String, scopes: String) = edit { it[K.ghLogin] = login; it[K.ghScopes] = scopes }
    suspend fun setTemperature(v: String) = edit { it[K.temperature] = v.trim() }
    suspend fun setMaxOutputTokens(v: Int) = edit { it[K.maxOut] = v.coerceAtLeast(0) }
    suspend fun setToolMode(v: String) = edit { it[K.toolMode] = v }
    suspend fun clearAll() { context.dataStore.edit { it.clear() } }
}
