package com.ansu.ai.core.settings

import android.content.Context
import android.content.SharedPreferences
import com.ansu.ai.core.model.AiSettings
import com.ansu.ai.core.model.AssistantLanguage
import com.ansu.ai.core.model.AutonomyMode
import com.ansu.ai.core.model.ProviderType
import com.ansu.ai.core.model.SettingsRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * SharedPreferences-backed implementation of [SettingsRepository].
 * Uses a dedicated prefs file ("ansu_settings") excluded from cloud backup
 * and device transfer rules so API keys stay local on device.
 *
 * Default provider is GEMINI when an API key is configured, otherwise LOCAL_OFFLINE
 * so Ansu AI works immediately out of the box with zero setup.
 */
class SettingsStore(
    context: Context,
    prefsName: String = PREFS_NAME
) : SettingsRepository {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)

    private val _settings = MutableStateFlow(loadFromPrefs())
    override val settings: StateFlow<AiSettings> = _settings.asStateFlow()

    override fun current(): AiSettings = _settings.value

    override fun update(transform: (AiSettings) -> AiSettings) {
        val updated = transform(_settings.value)
        save(updated)
    }

    override fun save(settings: AiSettings) {
        val sanitized = settings.copy(
            speechRate = settings.speechRate.coerceIn(0.5f, 2.0f),
            maxSteps = settings.maxSteps.coerceIn(1, 30),
            systemPersona = settings.systemPersona.ifBlank { AiSettings.DEFAULT_SYSTEM_PERSONA },
            actionSpeed = settings.actionSpeed.coerceIn(0.5f, 2.0f),
            screenWatchIntervalMs = settings.screenWatchIntervalMs.coerceIn(500L, 5000L),
            annotationTextColor = settings.annotationTextColor.trim().ifBlank { DEFAULT_ANNOTATION_TEXT_COLOR },
            annotationBgColor = settings.annotationBgColor.trim().ifBlank { DEFAULT_ANNOTATION_BG_COLOR },
            annotationAccentColor = settings.annotationAccentColor.trim().ifBlank { DEFAULT_ANNOTATION_ACCENT_COLOR }
        )
        prefs.edit()
            .putString(KEY_PROVIDER, sanitized.provider.name)
            .putString(KEY_API_KEY, sanitized.apiKey.trim())
            .putString(KEY_BASE_URL, sanitized.baseUrl.trim())
            .putString(KEY_MODEL, sanitized.model.trim())
            .putBoolean(KEY_VOICE_ENABLED, sanitized.voiceEnabled)
            .putBoolean(KEY_AUTO_LISTEN, sanitized.autoListen)
            .putFloat(KEY_SPEECH_RATE, sanitized.speechRate)
            .putString(KEY_AUTONOMY_MODE, sanitized.autonomyMode.name)
            .putBoolean(KEY_AUTO_MEMORY, sanitized.autoMemory)
            .putInt(KEY_MAX_STEPS, sanitized.maxSteps)
            .putString(KEY_SYSTEM_PERSONA, sanitized.systemPersona)
            .putFloat(KEY_ACTION_SPEED, sanitized.actionSpeed)
            .putBoolean(KEY_CONTINUOUS_SCREEN_WATCH, sanitized.continuousScreenWatch)
            .putLong(KEY_SCREEN_WATCH_INTERVAL_MS, sanitized.screenWatchIntervalMs)
            .putString(KEY_ANNOTATION_TEXT_COLOR, sanitized.annotationTextColor)
            .putString(KEY_ANNOTATION_BG_COLOR, sanitized.annotationBgColor)
            .putString(KEY_ANNOTATION_ACCENT_COLOR, sanitized.annotationAccentColor)
            .putString(KEY_LANGUAGE, sanitized.language.name)
            .putBoolean(KEY_MANUAL_TAKEOVER_AUTO_PAUSE, sanitized.manualTakeoverAutoPause)
            .apply()
        _settings.value = sanitized
    }

    override fun resetToDefaults() {
        prefs.edit().clear().apply()
        _settings.value = defaultSettings()
    }

    private fun loadFromPrefs(): AiSettings {
        val apiKey = prefs.getString(KEY_API_KEY, "")?.trim().orEmpty()
        val fallbackProvider = defaultProviderForKey(apiKey)
        val storedProviderName = prefs.getString(KEY_PROVIDER, null)
        val provider = storedProviderName
            ?.let { runCatching { ProviderType.valueOf(it) }.getOrNull() }
            ?: fallbackProvider

        val baseUrl = prefs.getString(KEY_BASE_URL, null)
            ?.takeIf { it.isNotBlank() }
            ?: provider.defaultBaseUrl

        val model = prefs.getString(KEY_MODEL, null)
            ?.takeIf { it.isNotBlank() }
            ?: provider.defaultModel

        val autonomyMode = prefs.getString(KEY_AUTONOMY_MODE, null)
            ?.let { runCatching { AutonomyMode.valueOf(it) }.getOrNull() }
            ?: AutonomyMode.BALANCED

        val language = prefs.getString(KEY_LANGUAGE, null)
            ?.let { runCatching { AssistantLanguage.valueOf(it) }.getOrNull() }
            ?: AssistantLanguage.AUTO_HINGLISH

        return AiSettings(
            provider = provider,
            apiKey = apiKey,
            baseUrl = baseUrl,
            model = model,
            voiceEnabled = prefs.getBoolean(KEY_VOICE_ENABLED, true),
            autoListen = prefs.getBoolean(KEY_AUTO_LISTEN, false),
            speechRate = prefs.getFloat(KEY_SPEECH_RATE, 1.0f).coerceIn(0.5f, 2.0f),
            autonomyMode = autonomyMode,
            autoMemory = prefs.getBoolean(KEY_AUTO_MEMORY, true),
            maxSteps = prefs.getInt(KEY_MAX_STEPS, 12).coerceIn(1, 30),
            systemPersona = prefs.getString(KEY_SYSTEM_PERSONA, null)
                ?.takeIf { it.isNotBlank() }
                ?: AiSettings.DEFAULT_SYSTEM_PERSONA,
            actionSpeed = prefs.getFloat(KEY_ACTION_SPEED, 1.0f).coerceIn(0.5f, 2.0f),
            continuousScreenWatch = prefs.getBoolean(KEY_CONTINUOUS_SCREEN_WATCH, true),
            screenWatchIntervalMs = prefs.getLong(KEY_SCREEN_WATCH_INTERVAL_MS, 1200L).coerceIn(500L, 5000L),
            annotationTextColor = prefs.getString(KEY_ANNOTATION_TEXT_COLOR, null)
                ?.trim()
                ?.takeIf { it.isNotBlank() }
                ?: DEFAULT_ANNOTATION_TEXT_COLOR,
            annotationBgColor = prefs.getString(KEY_ANNOTATION_BG_COLOR, null)
                ?.trim()
                ?.takeIf { it.isNotBlank() }
                ?: DEFAULT_ANNOTATION_BG_COLOR,
            annotationAccentColor = prefs.getString(KEY_ANNOTATION_ACCENT_COLOR, null)
                ?.trim()
                ?.takeIf { it.isNotBlank() }
                ?: DEFAULT_ANNOTATION_ACCENT_COLOR,
            language = language,
            manualTakeoverAutoPause = prefs.getBoolean(KEY_MANUAL_TAKEOVER_AUTO_PAUSE, true)
        )
    }

    companion object {
        const val PREFS_NAME = "ansu_settings"

        private const val KEY_PROVIDER = "provider"
        private const val KEY_API_KEY = "api_key"
        private const val KEY_BASE_URL = "base_url"
        private const val KEY_MODEL = "model"
        private const val KEY_VOICE_ENABLED = "voice_enabled"
        private const val KEY_AUTO_LISTEN = "auto_listen"
        private const val KEY_SPEECH_RATE = "speech_rate"
        private const val KEY_AUTONOMY_MODE = "autonomy_mode"
        private const val KEY_AUTO_MEMORY = "auto_memory"
        private const val KEY_MAX_STEPS = "max_steps"
        private const val KEY_SYSTEM_PERSONA = "system_persona"
        private const val KEY_ACTION_SPEED = "action_speed"
        private const val KEY_CONTINUOUS_SCREEN_WATCH = "continuous_screen_watch"
        private const val KEY_SCREEN_WATCH_INTERVAL_MS = "screen_watch_interval_ms"
        private const val KEY_ANNOTATION_TEXT_COLOR = "annotation_text_color"
        private const val KEY_ANNOTATION_BG_COLOR = "annotation_bg_color"
        private const val KEY_ANNOTATION_ACCENT_COLOR = "annotation_accent_color"
        private const val KEY_LANGUAGE = "language"
        private const val KEY_MANUAL_TAKEOVER_AUTO_PAUSE = "manual_takeover_auto_pause"

        private const val DEFAULT_ANNOTATION_TEXT_COLOR = "#E6FBFF"
        private const val DEFAULT_ANNOTATION_BG_COLOR = "#E60F1420"
        private const val DEFAULT_ANNOTATION_ACCENT_COLOR = "#00E5FF"

        fun defaultProviderForKey(apiKey: String): ProviderType =
            if (apiKey.isNotBlank()) ProviderType.GEMINI else ProviderType.LOCAL_OFFLINE

        fun defaultSettings(apiKey: String = ""): AiSettings {
            val provider = defaultProviderForKey(apiKey)
            return AiSettings(
                provider = provider,
                apiKey = apiKey,
                baseUrl = provider.defaultBaseUrl,
                model = provider.defaultModel
            )
        }
    }
}
