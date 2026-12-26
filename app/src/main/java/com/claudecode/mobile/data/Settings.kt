package com.claudecode.mobile.data

import android.content.Context
import com.claudecode.mobile.agent.ModelInfo
import org.json.JSONArray
import org.json.JSONObject

/** App settings: provider keys, models and the custom endpoint. Stored on this phone only. */
class Settings(context: Context) {

    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val secrets = context.getSharedPreferences("settings_secrets", Context.MODE_PRIVATE)

    init {
        migrateLegacy()
        migratePlaintextKeys()
    }

    /** "provider:<preset id>" or "custom". */
    var active: String
        get() = prefs.getString(KEY_ACTIVE, "provider:anthropic") ?: "provider:anthropic"
        set(value) {
            prefs.edit().putString(KEY_ACTIVE, value).apply()
        }

    fun keyFor(id: String): String = SecretStore.decrypt(secrets.getString("key_$id", "") ?: "")

    fun setKeyFor(id: String, key: String) {
        if (key.isEmpty()) {
            secrets.edit().remove("key_$id").apply()
        } else {
            val encrypted = SecretStore.encrypt(key)
            if (encrypted.isEmpty()) {
                secrets.edit().remove("key_$id").apply()
            } else {
                secrets.edit().putString("key_$id", encrypted).apply()
            }
        }
        // Never keep a plaintext copy in the old prefs file.
        if (prefs.contains("key_$id")) prefs.edit().remove("key_$id").apply()
    }

    fun modelFor(id: String): String = prefs.getString("model_$id", "") ?: ""

    fun setModelFor(id: String, model: String) {
        prefs.edit().putString("model_$id", model).apply()
    }

    /** All models fetched from this provider/endpoint, saved so chat can switch models later. */
    fun catalogFor(id: String): List<ModelInfo> {
        val raw = prefs.getString("models_$id", "") ?: ""
        if (raw.isBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val modelId = o.optString("id")
                if (modelId.isBlank()) null else ModelInfo(modelId, o.optString("label").ifBlank { modelId })
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun setCatalogFor(id: String, models: List<ModelInfo>) {
        val arr = JSONArray()
        models.forEach { m -> arr.put(JSONObject().put("id", m.id).put("label", m.label)) }
        prefs.edit().putString("models_$id", arr.toString()).apply()
    }

    var customName: String
        get() = prefs.getString("custom_name", "") ?: ""
        set(value) {
            prefs.edit().putString("custom_name", value).apply()
        }

    var customUrl: String
        get() = prefs.getString("custom_url", "") ?: ""
        set(value) {
            prefs.edit().putString("custom_url", value).apply()
        }

    var customKind: ApiKind
        get() = ApiKind.fromWire(prefs.getString("custom_kind", ApiKind.OPENAI.wire) ?: ApiKind.OPENAI.wire)
        set(value) {
            prefs.edit().putString("custom_kind", value.wire).apply()
        }

    fun providerConfig(preset: ProviderPreset): ProviderConfig = ProviderConfig(
        name = preset.name,
        kind = preset.kind,
        baseUrl = preset.baseUrl,
        apiKey = keyFor(preset.id),
        model = modelFor(preset.id)
    )

    fun customConfig(): ProviderConfig {
        val kind = customKind
        return ProviderConfig(
            name = customName.trim().ifEmpty { Providers.CUSTOM_DEFAULT_NAME },
            kind = kind,
            baseUrl = Providers.normalizeBase(kind, customUrl, ""),
            apiKey = keyFor(Providers.CUSTOM_ID),
            model = modelFor(Providers.CUSTOM_ID)
        )
    }

    fun activeConfig(): ProviderConfig {
        val current = active
        if (current == "custom") return customConfig()
        val id = current.removePrefix("provider:")
        val preset = Providers.find(id) ?: Providers.find("anthropic") ?: Providers.ALL.first()
        return providerConfig(preset)
    }

    /** The old app stored one Anthropic key + endpoint. Move it to the new layout once. */
    private fun migrateLegacy() {
        if (prefs.contains(KEY_ACTIVE)) return
        val legacyKey = prefs.getString("api_key", "") ?: ""
        val legacyModel = prefs.getString("model", "") ?: ""
        val legacyEndpoint = prefs.getString("endpoint", null)
        val legacyAuth = prefs.getString("auth_mode", null)
        val isCustomEndpoint = !legacyEndpoint.isNullOrBlank() && legacyEndpoint != LEGACY_ENDPOINT
        val editor = prefs.edit()
        if (isCustomEndpoint || legacyAuth == LEGACY_BEARER) {
            editor.putString("custom_kind", ApiKind.ANTHROPIC.wire)
            editor.putString("custom_name", "Purana endpoint")
            editor.putString("custom_url", legacyEndpoint.orEmpty())
            editor.putString("key_${Providers.CUSTOM_ID}", legacyKey)
            editor.putString("model_${Providers.CUSTOM_ID}", legacyModel.ifBlank { DEFAULT_ANTHROPIC_MODEL })
            editor.putString(KEY_ACTIVE, "custom")
        } else if (legacyKey.startsWith("AIza")) {
            // Looks like a Google Gemini key: start the user on the Gemini provider.
            editor.putString("key_gemini", legacyKey)
            editor.putString("model_gemini", "")
            editor.putString(KEY_ACTIVE, "provider:gemini")
        } else {
            editor.putString("key_anthropic", legacyKey)
            editor.putString("model_anthropic", legacyModel.ifBlank { DEFAULT_ANTHROPIC_MODEL })
            editor.putString(KEY_ACTIVE, "provider:anthropic")
        }
        editor.remove("api_key")
        editor.apply()
    }

    /** Encrypts API keys left in plaintext by older versions, then removes the plaintext copies. */
    private fun migratePlaintextKeys() {
        val editor = prefs.edit()
        var changed = false
        for ((name, value) in prefs.all) {
            if (name == "api_key") {
                if (value is String && value.isNotEmpty() && secrets.getString("key_anthropic", null) == null) {
                    val encrypted = SecretStore.encrypt(value)
                    if (encrypted.isNotEmpty()) secrets.edit().putString("key_anthropic", encrypted).apply()
                }
                editor.remove(name)
                changed = true
                continue
            }
            if (!name.startsWith("key_") || value !is String) continue
            if (value.isNotEmpty() && secrets.getString(name, null) == null) {
                val encrypted = SecretStore.encrypt(value)
                if (encrypted.isNotEmpty()) secrets.edit().putString(name, encrypted).apply()
            }
            editor.remove(name)
            changed = true
        }
        if (changed) editor.apply()
    }

    companion object {
        const val DEFAULT_ANTHROPIC_MODEL = "claude-opus-5-6"
        private const val KEY_ACTIVE = "active"
        private const val LEGACY_ENDPOINT = "https://api.anthropic.com/v1/messages"
        private const val LEGACY_BEARER = "bearer"
    }
}
