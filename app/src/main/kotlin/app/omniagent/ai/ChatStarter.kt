package app.omniagent.ai

import kotlinx.coroutines.flow.first

/**
 * Creates a conversation with the default provider/model and, when [text] is given, sends it and starts the agent.
 * Returns the conversation id. When no provider exists the conversation is still created; the chat explains what is missing.
 */
suspend fun AppContainer.newChat(projectId: String?, text: String?, agentMode: Boolean? = null): String {
    val provider = providers.observeProviders().first().filter { it.enabled }.let { l -> l.firstOrNull { it.isDefault } ?: l.firstOrNull() }
    val agent = agentMode ?: settings.current().defaultAgentMode
    val conv = chats.create(projectId, provider?.id, provider?.defaultModelId, agent)
    if (!text.isNullOrBlank()) {
        chats.addUserMessage(conv.id, text.trim(), emptyList())
        runner.start(conv.id)
    }
    return conv.id
}
