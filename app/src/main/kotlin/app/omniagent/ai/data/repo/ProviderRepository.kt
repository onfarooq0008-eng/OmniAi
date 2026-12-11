package app.omniagent.ai.data.repo

import app.omniagent.ai.data.db.AppDatabase
import app.omniagent.ai.data.db.ModelEntity
import app.omniagent.ai.data.db.ProviderEntity
import app.omniagent.ai.data.security.CredentialStore
import app.omniagent.ai.data.toConfig
import app.omniagent.ai.data.toEntity
import app.omniagent.core.http.HttpTransport
import app.omniagent.core.provider.ConnectionTestResult
import app.omniagent.core.provider.ModelInfo
import app.omniagent.core.provider.ProviderConfig
import app.omniagent.core.provider.ProviderException
import app.omniagent.core.provider.ProviderRegistry
import app.omniagent.core.provider.ErrorMapper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow

class ProviderRepository(
    private val db: AppDatabase,
    private val creds: CredentialStore,
    private val http: HttpTransport,
    val registry: ProviderRegistry,
) {
    fun observeProviders(): Flow<List<ProviderEntity>> = db.providers().observeAll()
    fun observeModels(providerId: String): Flow<List<ModelEntity>> = db.models().observe(providerId)
    fun observeRecents(): Flow<List<ModelEntity>> = db.models().observeRecents()

    suspend fun provider(id: String): ProviderEntity? = db.providers().get(id)

    /** The full config including the key, or null when the provider or its key is missing. */
    suspend fun config(id: String): ProviderConfig? {
        val e = db.providers().get(id) ?: return null
        val key = creds.get(CredentialStore.providerKey(id)) ?: ""
        return e.toConfig(key)
    }

    fun hasKey(id: String): Boolean = creds.get(CredentialStore.providerKey(id)).isNullOrBlank().not()
    fun maskedKey(id: String): String = CredentialStore.mask(creds.get(CredentialStore.providerKey(id)))

    /** Saves a provider. [apiKey] null keeps the stored key; blank removes nothing (use [clearKey]). */
    suspend fun save(entity: ProviderEntity, apiKey: String?) {
        val existing = db.providers().all()
        val makeDefault = entity.isDefault || existing.none { it.id != entity.id }
        db.providers().upsert(entity.copy(isDefault = makeDefault))
        if (makeDefault) db.providers().setDefault(entity.id)
        if (!apiKey.isNullOrBlank()) creds.put(CredentialStore.providerKey(entity.id), apiKey.trim())
    }

    fun clearKey(id: String) = creds.remove(CredentialStore.providerKey(id))

    suspend fun delete(id: String) {
        val wasDefault = db.providers().get(id)?.isDefault == true
        db.providers().delete(id)
        db.models().deleteAll(id)
        creds.remove(CredentialStore.providerKey(id))
        if (wasDefault) db.providers().all().firstOrNull()?.let { db.providers().setDefault(it.id) }
    }

    suspend fun setDefault(id: String) = db.providers().setDefault(id)
    suspend fun setEnabled(id: String, enabled: Boolean) = db.providers().setEnabled(id, enabled)
    suspend fun setDefaultModel(providerId: String, modelId: String?) = db.providers().setDefaultModel(providerId, modelId)

    /** Real request against the provider. Never reports success from a stub. */
    suspend fun test(cfg: ProviderConfig, model: String?): ConnectionTestResult =
        try { registry.adapter(cfg.protocol).testConnection(cfg, model, http) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            val pe = e as? ProviderException ?: ErrorMapper.fromThrowable(e)
            ConnectionTestResult(false, false, null, emptyList(), pe, null)
        }

    suspend fun saveTestResult(id: String, r: ConnectionTestResult) =
        db.providers().saveTest(id, r.ok, r.authVerified, System.currentTimeMillis(), r.summary())

    /** Fetches the provider's own model list and merges it with favorites and recents. Returns the number of models. */
    suspend fun refreshModels(id: String): Int {
        val cfg = config(id) ?: throw ProviderException(app.omniagent.core.provider.ErrorKind.BAD_REQUEST, "Provider not found")
        val models: List<ModelInfo> = registry.adapter(cfg.protocol).listModels(cfg, http)
        val now = System.currentTimeMillis()
        val previous = db.models().all(id).associateBy { it.modelId }
        db.models().deleteFetched(id)
        db.models().upsertAll(models.map { it.toEntity(id, now, previous[it.id]) })
        return models.size
    }

    /** For providers that cannot list models: the user types an id; capabilities stay Unknown. */
    suspend fun addManualModel(providerId: String, modelId: String) {
        val id = modelId.trim()
        if (id.isEmpty()) return
        val prev = db.models().get(providerId, id)
        db.models().upsert(prev ?: ModelEntity(providerId, id, id, manuallyAdded = true, fetchedAt = System.currentTimeMillis()))
    }

    suspend fun setFavorite(providerId: String, modelId: String, fav: Boolean) = db.models().setFavorite(providerId, modelId, fav)
    suspend fun markUsed(providerId: String, modelId: String) {
        if (db.models().get(providerId, modelId) == null) addManualModel(providerId, modelId)
        db.models().markUsed(providerId, modelId, System.currentTimeMillis())
    }
    suspend fun model(providerId: String, modelId: String): ModelEntity? = db.models().get(providerId, modelId)
}
