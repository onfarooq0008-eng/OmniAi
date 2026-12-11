package app.omniagent.ai.data

import app.omniagent.ai.data.db.ConversationEntity
import app.omniagent.ai.data.db.MessageEntity
import app.omniagent.ai.data.db.ModelEntity
import app.omniagent.ai.data.db.ProviderEntity
import app.omniagent.core.json.Jx
import app.omniagent.core.json.asArray
import app.omniagent.core.json.asObject
import app.omniagent.core.json.getObject
import app.omniagent.core.json.getString
import app.omniagent.core.provider.ModelInfo
import app.omniagent.core.provider.ProviderConfig
import app.omniagent.core.provider.Tri
import app.omniagent.core.provider.ToolCall
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

fun ProviderEntity.toConfig(apiKey: String): ProviderConfig = ProviderConfig(
    id = id, name = name, protocol = protocol, baseUrl = baseUrl, apiKey = apiKey,
    authHeader = authHeader, authScheme = authScheme,
    extraHeaders = extraHeadersJson?.let { Jx.parseObject(it) }?.entries?.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.content?.let { k to it } }?.toMap() ?: emptyMap(),
    extraBody = extraBodyJson?.let { Jx.parseObject(it) },
    chatPath = chatPath, modelsPath = modelsPath, maxTokensParam = maxTokensParam, streamUsage = streamUsage,
    keyCheckPath = keyCheckPath, modelListNeedsAuth = modelListNeedsAuth, nativeDocuments = nativeDocuments,
)

fun ModelInfo.toEntity(providerId: String, now: Long, previous: ModelEntity?) = ModelEntity(
    providerId = providerId, modelId = id, displayName = displayName, description = description,
    contextWindow = contextWindow, maxOutputTokens = maxOutputTokens, tools = tools.name, vision = vision.name, streaming = streaming.name,
    isChat = isChat, promptPricePerMTok = promptPricePerMTok, completionPricePerMTok = completionPricePerMTok,
    favorite = previous?.favorite ?: false, manuallyAdded = previous?.manuallyAdded ?: false, lastUsedAt = previous?.lastUsedAt, fetchedAt = now,
)

fun String.toTri(): Tri = runCatching { Tri.valueOf(this) }.getOrDefault(Tri.UNKNOWN)

fun triLabel(t: String, yes: String = "Yes", no: String = "No"): String = when (t.toTri()) { Tri.YES -> yes; Tri.NO -> no; Tri.UNKNOWN -> "Unknown" }

// ---- tool calls & attachments stored as JSON in messages ---------------------------------------------------

fun List<ToolCall>.toJson(): String = JsonArray(map { c ->
    Jx.obj("id" to c.id, "name" to c.name, "arguments" to c.arguments, "extra" to c.extra, "argumentsError" to c.argumentsError)
}).toString()

fun String.toToolCalls(): List<ToolCall> = Jx.parseOrNull(this)?.asArray?.mapNotNull { e ->
    val o = e.asObject ?: return@mapNotNull null
    ToolCall(o.getString("id") ?: return@mapNotNull null, o.getString("name") ?: return@mapNotNull null, o.getObject("arguments") ?: JsonObject(emptyMap()), o.getString("argumentsError"), o.getObject("extra"))
} ?: emptyList()

/** What the UI and the history builder need to know about one attachment. Text content is stored here, images/PDFs as files. */
data class Attachment(
    val name: String,
    /** image | text | pdf | unsupported */
    val kind: String,
    val mime: String? = null,
    val path: String? = null,
    val text: String? = null,
    val notices: List<String> = emptyList(),
    val sizeBytes: Long = 0,
) {
    fun toJson(): JsonObject = Jx.obj("name" to name, "kind" to kind, "mime" to mime, "path" to path, "text" to text, "notices" to notices, "size" to sizeBytes)

    companion object {
        fun fromJson(o: JsonObject) = Attachment(
            o.getString("name") ?: "file", o.getString("kind") ?: "text", o.getString("mime"), o.getString("path"), o.getString("text"),
            o["notices"]?.asArray?.mapNotNull { (it as? JsonPrimitive)?.content } ?: emptyList(), (o["size"] as? JsonPrimitive)?.content?.toLongOrNull() ?: 0,
        )

        fun listToJson(l: List<Attachment>): String? = if (l.isEmpty()) null else JsonArray(l.map { it.toJson() }).toString()
        fun listFromJson(s: String?): List<Attachment> = s?.let { Jx.parseOrNull(it)?.asArray }?.mapNotNull { it.asObject?.let(::fromJson) } ?: emptyList()
    }
}

val MessageEntity.attachments: List<Attachment> get() = Attachment.listFromJson(attachmentsJson)
val ConversationEntity.isEmptyTitle: Boolean get() = title.isBlank() || title == "New chat"
