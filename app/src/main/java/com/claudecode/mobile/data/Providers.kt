package com.claudecode.mobile.data

/** Wire format of an API. */
enum class ApiKind(val wire: String, val label: String) {
    OPENAI("openai", "OpenAI-compatible"),
    ANTHROPIC("anthropic", "Anthropic"),
    GEMINI("gemini", "Gemini");

    companion object {
        fun fromWire(value: String): ApiKind = entries.firstOrNull { it.wire == value } ?: OPENAI
    }
}

data class ProviderPreset(
    val id: String,
    val name: String,
    val kind: ApiKind,
    val baseUrl: String,
    val keyHint: String
)

/** A ready-to-use provider/endpoint with key and model. */
data class ProviderConfig(
    val name: String,
    val kind: ApiKind,
    val baseUrl: String,
    val apiKey: String,
    val model: String
)

object Providers {
    const val CUSTOM_ID = "custom"
    const val CUSTOM_DEFAULT_NAME = "Custom endpoint"

    /** Built-in providers. Users pick one, add a key, then fetch its models. */
    val ALL = listOf(
        ProviderPreset("anthropic", "Anthropic (Claude)", ApiKind.ANTHROPIC, "https://api.anthropic.com", "sk-ant-..."),
        ProviderPreset("gemini", "Google Gemini", ApiKind.GEMINI, "https://generativelanguage.googleapis.com", "AIza..."),
        ProviderPreset("grok", "xAI Grok", ApiKind.OPENAI, "https://api.x.ai/v1", "xai-..."),
        ProviderPreset("openrouter", "OpenRouter", ApiKind.OPENAI, "https://openrouter.ai/api/v1", "sk-or-..."),
        ProviderPreset("deepseek", "DeepSeek", ApiKind.OPENAI, "https://api.deepseek.com", "sk-..."),
        ProviderPreset("groq", "Groq", ApiKind.OPENAI, "https://api.groq.com/openai/v1", "gsk_..."),
        ProviderPreset("mistral", "Mistral", ApiKind.OPENAI, "https://api.mistral.ai/v1", "..."),
        ProviderPreset("openai", "OpenAI", ApiKind.OPENAI, "https://api.openai.com/v1", "sk-...")
    )

    fun find(id: String): ProviderPreset? = ALL.firstOrNull { it.id == id }

    /**
     * Cleans a base URL typed by the user for [kind].
     * Adds https, removes a full endpoint path if the user pasted one, and adds `/v1` to a bare
     * host for OpenAI-compatible APIs. Empty input returns [defaultBase].
     */
    fun normalizeBase(kind: ApiKind, input: String, defaultBase: String): String {
        var url = input.trim()
        if (url.isEmpty()) return defaultBase
        if (!url.startsWith("http://", ignoreCase = true) && !url.startsWith("https://", ignoreCase = true)) {
            url = "https://$url"
        }
        url = url.trimEnd('/')
        when (kind) {
            ApiKind.ANTHROPIC -> {
                for (suffix in listOf("/v1/messages", "/messages", "/v1/models", "/models")) {
                    if (url.endsWith(suffix, ignoreCase = true)) {
                        url = url.dropLast(suffix.length).trimEnd('/')
                        break
                    }
                }
            }
            ApiKind.OPENAI -> {
                for (suffix in listOf("/chat/completions", "/completions", "/models")) {
                    if (url.endsWith(suffix, ignoreCase = true)) {
                        url = url.dropLast(suffix.length).trimEnd('/')
                        break
                    }
                }
                val afterScheme = url.substringAfter("://")
                if (!afterScheme.contains('/')) url += "/v1"
            }
            ApiKind.GEMINI -> {
                val marker = url.indexOf("/v1beta", ignoreCase = true)
                if (marker > 0) url = url.substring(0, marker).trimEnd('/')
            }
        }
        return url.ifEmpty { defaultBase }
    }
}
