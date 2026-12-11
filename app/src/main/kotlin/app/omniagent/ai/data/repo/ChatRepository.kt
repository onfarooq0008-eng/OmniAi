package app.omniagent.ai.data.repo

import android.content.Context
import android.net.Uri
import android.util.Base64
import app.omniagent.ai.data.Attachment
import app.omniagent.ai.data.attachments
import app.omniagent.ai.data.db.AppDatabase
import app.omniagent.ai.data.db.ConversationEntity
import app.omniagent.ai.data.db.MessageEntity
import app.omniagent.ai.data.toToolCalls
import app.omniagent.core.docs.DocKind
import app.omniagent.core.docs.DocumentExtractor
import app.omniagent.core.provider.ChatMessage
import app.omniagent.core.provider.DocumentPart
import app.omniagent.core.provider.ImagePart
import app.omniagent.core.provider.Role
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

class ChatRepository(private val context: Context, private val db: AppDatabase) {
    private val attachDir = File(context.filesDir, "attachments").also { it.mkdirs() }

    fun observeConversations(projectId: String? = null): Flow<List<ConversationEntity>> = db.conversations().observeActive(projectId)
    fun observeArchived(): Flow<List<ConversationEntity>> = db.conversations().observeArchived()
    fun observeConversation(id: String): Flow<ConversationEntity?> = db.conversations().observe(id)
    fun observeMessages(id: String): Flow<List<MessageEntity>> = db.messages().observe(id)
    suspend fun conversation(id: String): ConversationEntity? = db.conversations().get(id)
    suspend fun search(q: String): List<ConversationEntity> = if (q.isBlank()) emptyList() else db.conversations().search(q.trim())

    suspend fun create(projectId: String?, providerId: String?, modelId: String?, agentMode: Boolean): ConversationEntity {
        val now = System.currentTimeMillis()
        val c = ConversationEntity(UUID.randomUUID().toString(), "New chat", projectId, providerId, modelId, agentMode, createdAt = now, updatedAt = now)
        db.conversations().upsert(c)
        return c
    }

    suspend fun rename(id: String, title: String) = db.conversations().rename(id, title.trim().ifBlank { "Untitled" }.take(120), System.currentTimeMillis())
    suspend fun setPinned(id: String, v: Boolean) = db.conversations().setPinned(id, v)
    suspend fun setArchived(id: String, v: Boolean) = db.conversations().setArchived(id, v)
    suspend fun setModel(id: String, providerId: String?, modelId: String?) = db.conversations().setModel(id, providerId, modelId)
    suspend fun setProject(id: String, projectId: String?) = db.conversations().setProject(id, projectId)
    suspend fun setAgentMode(id: String, v: Boolean) = db.conversations().setAgentMode(id, v)
    suspend fun saveDraft(id: String, draft: String) = db.conversations().setDraft(id, draft)

    suspend fun delete(id: String) = withContext(Dispatchers.IO) {
        db.conversations().delete(id)
        File(attachDir, id).deleteRecursively()
    }

    suspend fun deleteAll() = withContext(Dispatchers.IO) {
        db.conversations().deleteAll()
        attachDir.deleteRecursively(); attachDir.mkdirs()
    }

    suspend fun addUserMessage(conversationId: String, text: String, attachments: List<Attachment>): Long {
        val now = System.currentTimeMillis()
        val id = db.messages().insert(MessageEntity(conversationId = conversationId, role = "user", text = text, attachmentsJson = Attachment.listToJson(attachments), createdAt = now))
        val c = db.conversations().get(conversationId)
        if (c != null && (c.title == "New chat" || c.title.isBlank())) {
            val t = text.trim().lineSequence().firstOrNull().orEmpty().take(48).ifBlank { attachments.firstOrNull()?.name ?: "New chat" }
            db.conversations().rename(conversationId, t, now)
        } else db.conversations().touch(conversationId, now)
        return id
    }

    suspend fun updateMessageText(id: Long, text: String) {
        val m = db.messages().get(id) ?: return
        db.messages().update(m.copy(text = text))
    }

    suspend fun deleteFrom(conversationId: String, messageId: Long) = db.messages().deleteFrom(conversationId, messageId)
    suspend fun message(id: Long) = db.messages().get(id)

    suspend fun insertAssistant(conversationId: String, text: String, reasoning: String?, toolCallsJson: String?, modelId: String?, errorText: String? = null): Long =
        db.messages().insert(MessageEntity(conversationId = conversationId, role = "assistant", text = text, reasoning = reasoning?.ifBlank { null }, toolCallsJson = toolCallsJson, modelId = modelId, errorText = errorText, createdAt = System.currentTimeMillis()))
            .also { db.conversations().touch(conversationId, System.currentTimeMillis()) }

    suspend fun insertTool(conversationId: String, callId: String?, name: String?, text: String, isError: Boolean): Long =
        db.messages().insert(MessageEntity(conversationId = conversationId, role = "tool", text = text, toolCallId = callId, toolName = name, isError = isError, createdAt = System.currentTimeMillis()))

    suspend fun insertNotice(conversationId: String, text: String): Long =
        db.messages().insert(MessageEntity(conversationId = conversationId, role = "assistant", text = "", errorText = text, createdAt = System.currentTimeMillis()))

    /** Reads a picked file, applies size limits and extraction, and returns what will be stored. Images/PDFs are copied to private storage. */
    suspend fun prepareAttachment(conversationId: String, uri: Uri, nativePdf: Boolean): Attachment = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val name = resolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null } ?: "attachment"
        val safeName = name.replace(Regex("[\\\\/:*?\"<>|]"), "_")
        val mime = resolver.getType(uri)
        val bytes = resolver.openInputStream(uri)?.use { it.readBytes() } ?: return@withContext Attachment(safeName, "unsupported", notices = listOf("Could not open the file."))
        if (bytes.size > DocumentExtractor.MAX_FILE_BYTES) return@withContext Attachment(safeName, "unsupported", notices = listOf("File is larger than 20 MB and was not attached."), sizeBytes = bytes.size.toLong())
        val kind = DocumentExtractor.kindOf(safeName)
        fun store(): String {
            val dir = File(attachDir, conversationId).also { it.mkdirs() }
            val f = File(dir, "${System.currentTimeMillis()}-$safeName")
            f.writeBytes(bytes); return f.absolutePath
        }
        when {
            kind == DocKind.IMAGE || mime?.startsWith("image/") == true -> Attachment(safeName, "image", mime ?: "image/jpeg", store(), sizeBytes = bytes.size.toLong())
            kind == DocKind.PDF && nativePdf -> Attachment(safeName, "pdf", "application/pdf", store(), notices = listOf("Sent to the model as a native PDF document."), sizeBytes = bytes.size.toLong())
            else -> {
                val doc = DocumentExtractor.extract(safeName, bytes)
                if (doc.kind == DocKind.UNSUPPORTED && doc.text.isBlank()) Attachment(safeName, "unsupported", notices = doc.notices, sizeBytes = bytes.size.toLong())
                else Attachment(safeName, "text", mime, null, doc.text, doc.notices, bytes.size.toLong())
            }
        }
    }

    /** Conversation history in provider format. Attached text is inlined with its honest notices; images and native PDFs are re-read from storage. */
    suspend fun history(conversationId: String, includeImages: Boolean = true): List<ChatMessage> = withContext(Dispatchers.IO) {
        sanitize(db.messages().all(conversationId).mapNotNull { m ->
            when (m.role) {
                "user" -> {
                    val atts = m.attachments
                    val sb = StringBuilder(m.text)
                    for (a in atts.filter { it.kind == "text" }) {
                        sb.append("\n\n[Attached file: ${a.name}]")
                        if (a.notices.isNotEmpty()) sb.append("\n(Note: ${a.notices.joinToString(" ")})")
                        sb.append("\n```\n").append(a.text.orEmpty()).append("\n```")
                    }
                    for (a in atts.filter { it.kind == "unsupported" }) sb.append("\n\n[Attachment ${a.name} could not be read: ${a.notices.joinToString(" ")}]")
                    val images = if (includeImages) atts.filter { it.kind == "image" && it.path != null }.mapNotNull { a ->
                        runCatching { ImagePart(a.mime ?: "image/jpeg", Base64.encodeToString(File(a.path!!).readBytes(), Base64.NO_WRAP)) }.getOrNull()
                    } else emptyList()
                    val docs = atts.filter { it.kind == "pdf" && it.path != null }.mapNotNull { a ->
                        runCatching { DocumentPart("application/pdf", Base64.encodeToString(File(a.path!!).readBytes(), Base64.NO_WRAP), a.name) }.getOrNull()
                    }
                    ChatMessage(Role.USER, sb.toString(), images, docs)
                }
                "assistant" -> {
                    if (m.text.isBlank() && m.toolCallsJson == null) null
                    else ChatMessage(Role.ASSISTANT, m.text, toolCalls = m.toolCallsJson?.toToolCalls() ?: emptyList())
                }
                "tool" -> ChatMessage(Role.TOOL, m.text, toolCallId = m.toolCallId, toolName = m.toolName, isError = m.isError)
                else -> null
            }
        })
    }

    /** Providers reject a tool call without its result (e.g. after the app was closed mid-run): drop such incomplete pairs. */
    private fun sanitize(list: List<ChatMessage>): List<ChatMessage> {
        val out = ArrayList<ChatMessage>()
        var i = 0
        while (i < list.size) {
            val m = list[i]
            if (m.role == Role.ASSISTANT && m.toolCalls.isNotEmpty()) {
                val ids = m.toolCalls.map { it.id }.toSet()
                var j = i + 1
                val results = ArrayList<ChatMessage>()
                while (j < list.size && list[j].role == Role.TOOL) { results.add(list[j]); j++ }
                if (results.mapNotNull { it.toolCallId }.toSet().containsAll(ids)) { out.add(m); out.addAll(results.filter { it.toolCallId in ids }) }
                else if (m.text.isNotBlank()) out.add(m.copy(toolCalls = emptyList()))
                i = j
            } else if (m.role == Role.TOOL) i++ else { out.add(m); i++ }
        }
        return out
    }

    suspend fun exportMarkdown(conversationId: String): String {
        val c = db.conversations().get(conversationId)
        val sb = StringBuilder("# ${c?.title ?: "Conversation"}\n\n")
        for (m in db.messages().all(conversationId)) {
            when (m.role) {
                "user" -> sb.append("## You\n\n").append(m.text).append("\n\n")
                "assistant" -> if (m.text.isNotBlank()) sb.append("## Assistant\n\n").append(m.text).append("\n\n")
                "tool" -> sb.append("> Tool `${m.toolName}`: ").append(m.text.take(400).replace("\n", " ")).append("\n\n")
            }
        }
        return sb.toString()
    }

    fun clearAttachments() { attachDir.deleteRecursively(); attachDir.mkdirs() }
}
