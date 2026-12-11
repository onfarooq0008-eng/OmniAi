package app.omniagent.core.provider

/**
 * Starting points for the Add Provider screen. A preset only pre-fills connection settings (URL, auth header,
 * protocol). Models are always fetched live from the provider; [modelHint] is just placeholder text.
 */
data class ProviderPreset(
    val key: String,
    val displayName: String,
    val description: String,
    val protocol: String,
    val baseUrl: String,
    val authHeader: String = "Authorization",
    val authScheme: String = "Bearer",
    val maxTokensParam: String = "max_tokens",
    val streamUsage: Boolean = false,
    val keyCheckPath: String? = null,
    val modelListNeedsAuth: Boolean = false,
    val nativeDocuments: Boolean = false,
    val modelHint: String? = null,
    val keyHelpUrl: String? = null,
    val editableBaseUrl: Boolean = false,
    val needsApiKey: Boolean = true,
) {
    fun toConfig(id: String, name: String = displayName, apiKey: String, baseUrl: String = this.baseUrl, model: String? = null) = ProviderConfig(
        id = id, name = name, protocol = protocol, baseUrl = baseUrl, apiKey = apiKey,
        authHeader = authHeader, authScheme = authScheme, maxTokensParam = maxTokensParam, streamUsage = streamUsage,
        keyCheckPath = keyCheckPath, modelListNeedsAuth = modelListNeedsAuth, nativeDocuments = nativeDocuments,
        modelHint = model ?: modelHint,
    )
}

object ProviderPresets {
    val NVIDIA = ProviderPreset(
        key = "nvidia", displayName = "NVIDIA NIM",
        description = "NVIDIA API Catalog (OpenAI-compatible). Create a key at build.nvidia.com.",
        protocol = Protocols.OPENAI, baseUrl = "https://integrate.api.nvidia.com/v1",
        modelHint = "meta/llama-3.3-70b-instruct", keyHelpUrl = "https://build.nvidia.com/settings/api-keys",
    )
    val OPENROUTER = ProviderPreset(
        key = "openrouter", displayName = "OpenRouter",
        description = "One key for hundreds of models. Models and capabilities are loaded live.",
        protocol = Protocols.OPENAI, baseUrl = "https://openrouter.ai/api/v1",
        streamUsage = true, keyCheckPath = "/key", keyHelpUrl = "https://openrouter.ai/settings/keys",
    )
    val OPENAI = ProviderPreset(
        key = "openai", displayName = "OpenAI",
        description = "OpenAI platform API (chat completions).",
        protocol = Protocols.OPENAI, baseUrl = "https://api.openai.com/v1",
        maxTokensParam = "max_completion_tokens", streamUsage = true, modelListNeedsAuth = true, nativeDocuments = true,
        keyHelpUrl = "https://platform.openai.com/api-keys",
    )
    val GEMINI = ProviderPreset(
        key = "gemini", displayName = "Google Gemini",
        description = "Gemini API from Google AI Studio.",
        protocol = Protocols.GEMINI, baseUrl = "https://generativelanguage.googleapis.com/v1beta",
        authHeader = "x-goog-api-key", authScheme = "", modelListNeedsAuth = true, nativeDocuments = true,
        keyHelpUrl = "https://aistudio.google.com/apikey",
    )
    val ANTHROPIC = ProviderPreset(
        key = "anthropic", displayName = "Anthropic",
        description = "Anthropic Messages API.",
        protocol = Protocols.ANTHROPIC, baseUrl = "https://api.anthropic.com/v1",
        authHeader = "x-api-key", authScheme = "", modelListNeedsAuth = true, nativeDocuments = true,
        keyHelpUrl = "https://console.anthropic.com/settings/keys",
    )
    val GROQ = ProviderPreset("groq", "Groq", "OpenAI-compatible endpoint.", Protocols.OPENAI, "https://api.groq.com/openai/v1", modelListNeedsAuth = true, keyHelpUrl = "https://console.groq.com/keys")
    val MISTRAL = ProviderPreset("mistral", "Mistral", "OpenAI-compatible endpoint.", Protocols.OPENAI, "https://api.mistral.ai/v1", modelListNeedsAuth = true, keyHelpUrl = "https://console.mistral.ai/api-keys")
    val DEEPSEEK = ProviderPreset("deepseek", "DeepSeek", "OpenAI-compatible endpoint.", Protocols.OPENAI, "https://api.deepseek.com/v1", modelListNeedsAuth = true, keyHelpUrl = "https://platform.deepseek.com/api_keys")
    val XAI = ProviderPreset("xai", "xAI", "OpenAI-compatible endpoint.", Protocols.OPENAI, "https://api.x.ai/v1", modelListNeedsAuth = true, keyHelpUrl = "https://console.x.ai")
    val TOGETHER = ProviderPreset("together", "Together AI", "OpenAI-compatible endpoint.", Protocols.OPENAI, "https://api.together.xyz/v1", modelListNeedsAuth = true, keyHelpUrl = "https://api.together.ai/settings/api-keys")
    val CUSTOM_OPENAI = ProviderPreset(
        key = "custom-openai", displayName = "Custom (OpenAI-compatible)",
        description = "Any server that implements /chat/completions: vLLM, Ollama, LM Studio, LiteLLM, gateways...",
        protocol = Protocols.OPENAI, baseUrl = "", editableBaseUrl = true,
    )
    val CUSTOM_ANTHROPIC = ProviderPreset(
        key = "custom-anthropic", displayName = "Custom (Anthropic-compatible)",
        description = "A gateway or proxy that implements the Anthropic Messages API.",
        protocol = Protocols.ANTHROPIC, baseUrl = "", authHeader = "x-api-key", authScheme = "", editableBaseUrl = true,
    )
    val CUSTOM_GEMINI = ProviderPreset(
        key = "custom-gemini", displayName = "Custom (Gemini-compatible)",
        description = "A gateway or proxy that implements the Gemini generateContent API.",
        protocol = Protocols.GEMINI, baseUrl = "", authHeader = "x-goog-api-key", authScheme = "", editableBaseUrl = true,
    )

    val all: List<ProviderPreset> = listOf(
        NVIDIA, OPENROUTER, OPENAI, GEMINI, ANTHROPIC, GROQ, MISTRAL, DEEPSEEK, XAI, TOGETHER,
        CUSTOM_OPENAI, CUSTOM_ANTHROPIC, CUSTOM_GEMINI,
    )

    fun byKey(key: String): ProviderPreset? = all.firstOrNull { it.key == key }
}
