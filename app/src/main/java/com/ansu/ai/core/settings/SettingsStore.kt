package com.ansu.ai.core.settings

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import com.ansu.ai.core.model.AiSettings
import com.ansu.ai.core.model.AssistantLanguage
import com.ansu.ai.core.model.AutonomyMode
import com.ansu.ai.core.model.ListeningMode
import com.ansu.ai.core.model.ProviderType
import com.ansu.ai.core.model.SettingsRepository
import com.ansu.ai.core.model.migrateRetiredModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Abstraction for encrypting/decrypting stored API credentials so [SettingsStore]
 * can be verified cleanly on the JVM without Android Keystore hardware.
 */
interface SecretCipher {
    fun encrypt(plaintext: String): String
    fun decrypt(ciphertext: String): String

    /** True when the most recent [decrypt] call failed due to a Keystore/corruption error. */
    val lastDecryptFailed: Boolean get() = false

    /** Optional cleanup hook invoked by [SettingsStore.resetToDefaults]. */
    fun deleteKey() {}
}

/**
 * Android Keystore-backed AES-256-GCM cipher.
 *
 * Wire format:
 * - Encrypted values: `"enc:v1:" + Base64(12-byte IV || ciphertext+tag)`
 * - Legacy fallback values (`"plain:" + Base64(utf8)`) from older builds are still
 *   decoded on load so [SettingsStore] can immediately re-encrypt them to `"enc:v1:"`,
 *   but [encrypt] NEVER silently downgrades to plaintext.
 */
class AndroidKeyStoreCipher(
    private val keyAlias: String = KEY_ALIAS
) : SecretCipher {

    @Volatile
    private var _lastDecryptFailed: Boolean = false

    override val lastDecryptFailed: Boolean
        get() = _lastDecryptFailed

    override fun encrypt(plaintext: String): String {
        if (plaintext.isEmpty()) return ""
        return try {
            val key = getOrCreateKey()
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv
            if (iv == null || iv.size != GCM_IV_LENGTH_BYTES) {
                throw IllegalStateException("Unexpected GCM IV length: ${iv?.size ?: -1}")
            }
            val encrypted = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
            val payload = ByteArray(iv.size + encrypted.size)
            System.arraycopy(iv, 0, payload, 0, iv.size)
            System.arraycopy(encrypted, 0, payload, iv.size, encrypted.size)
            ENCRYPTED_PREFIX + Base64.getEncoder().encodeToString(payload)
        } catch (e: Exception) {
            safeLogW(TAG, "AndroidKeyStore encryption failed; refusing plaintext fallback: ${e.javaClass.simpleName}")
            throw IllegalStateException("AndroidKeyStore encryption unavailable: ${e.javaClass.simpleName}", e)
        }
    }

    override fun decrypt(ciphertext: String): String {
        _lastDecryptFailed = false
        if (ciphertext.isEmpty()) return ""
        return when {
            ciphertext.startsWith(ENCRYPTED_PREFIX) -> try {
                val payload = Base64.getDecoder().decode(ciphertext.removePrefix(ENCRYPTED_PREFIX))
                if (payload.size <= GCM_IV_LENGTH_BYTES) {
                    _lastDecryptFailed = true
                    return ""
                }
                val iv = payload.copyOfRange(0, GCM_IV_LENGTH_BYTES)
                val encrypted = payload.copyOfRange(GCM_IV_LENGTH_BYTES, payload.size)
                val cipher = Cipher.getInstance(TRANSFORMATION)
                cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
                String(cipher.doFinal(encrypted), Charsets.UTF_8)
            } catch (e: Exception) {
                _lastDecryptFailed = true
                safeLogW(TAG, "Failed to decrypt stored credential: ${e.javaClass.simpleName}")
                ""
            }
            ciphertext.startsWith(FALLBACK_PREFIX) -> try {
                val bytes = Base64.getDecoder().decode(ciphertext.removePrefix(FALLBACK_PREFIX))
                String(bytes, Charsets.UTF_8)
            } catch (_: Exception) {
                _lastDecryptFailed = true
                ""
            }
            // Legacy plaintext value (pre-migration).
            else -> ciphertext
        }
    }

    override fun deleteKey() {
        synchronized(keyLock) {
            try {
                val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
                if (keyStore.containsAlias(keyAlias)) {
                    keyStore.deleteEntry(keyAlias)
                }
            } catch (e: Exception) {
                safeLogW(TAG, "Failed to delete Keystore alias: ${e.javaClass.simpleName}")
            }
        }
    }

    private fun getOrCreateKey(): SecretKey = synchronized(keyLock) {
        val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val existing = keyStore.getKey(keyAlias, null) as? SecretKey
        if (existing != null) return@synchronized existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        generator.generateKey()
    }

    companion object {
        private val keyLock = Any()
        private const val TAG = "AnsuKeyStoreCipher"
        const val KEY_ALIAS = "ansu_settings_key_v1"
        private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_IV_LENGTH_BYTES = 12
        private const val GCM_TAG_LENGTH_BITS = 128
        const val ENCRYPTED_PREFIX = "enc:v1:"
        const val FALLBACK_PREFIX = "plain:"
    }
}

private fun safeLogW(tag: String, message: String) {
    runCatching { Log.w(tag, message) }
}

/**
 * SharedPreferences-backed implementation of [SettingsRepository].
 *
 * Uses a dedicated prefs file ("ansu_settings") excluded from cloud backup
 * and device transfer rules, and encrypts per-provider API keys using [SecretCipher]
 * (default: [AndroidKeyStoreCipher] AES-256-GCM).
 *
 * Transparently migrates legacy plaintext `api_key` and retired 2025/2026 model IDs
 * on first load, removing the plaintext `api_key` preference key after migration.
 */
class SettingsStore internal constructor(
    private val prefs: SharedPreferences,
    private val cipher: SecretCipher
) : SettingsRepository {

    constructor(
        context: Context,
        prefsName: String = PREFS_NAME,
        cipher: SecretCipher = AndroidKeyStoreCipher()
    ) : this(
        prefs = context.applicationContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE),
        cipher = cipher
    )

    private val lock = Any()
    private val failedDecryptProviders = mutableSetOf<ProviderType>()
    private val pendingEncryptProviders = mutableSetOf<ProviderType>()
    private var legacyDecryptFailed = false

    @Volatile
    private var _lastCryptoError: String? = null

    /** Honest description of the most recent Keystore/cipher failure, or `null` when healthy. */
    val lastCryptoError: String?
        get() = _lastCryptoError

    /** True when encryption degraded or a stored key could not be decrypted. */
    val isEncryptionDegraded: Boolean
        get() = _lastCryptoError != null

    /** Returns providers whose persisted ciphertext could not be decrypted and is being preserved untouched. */
    fun undecryptableProviders(): Set<ProviderType> = synchronized(lock) { failedDecryptProviders.toSet() }

    private val _settings = MutableStateFlow(synchronized(lock) { loadFromPrefsLocked() })
    override val settings: StateFlow<AiSettings> = _settings.asStateFlow()

    override fun current(): AiSettings = _settings.value

    override fun update(transform: (AiSettings) -> AiSettings) {
        synchronized(lock) {
            val updated = transform(_settings.value)
            saveLocked(updated)
        }
    }

    override fun save(settings: AiSettings) {
        synchronized(lock) {
            saveLocked(settings)
        }
    }

    private fun saveLocked(settings: AiSettings) {
        val previous = _settings.value
        val targetProvider = settings.provider

        // Strict per-provider API key isolation: never copy previous provider's key into another provider.
        val cleanedKeys = settings.providerApiKeys
            .filterKeys { it != ProviderType.LOCAL_OFFLINE }
            .mapValues { it.value.trim() }
            .filterValues { it.isNotEmpty() }
            .toMutableMap()

        if (targetProvider != ProviderType.LOCAL_OFFLINE) {
            val trimmedLegacyKey = settings.apiKey.trim()
            if (previous.provider == targetProvider) {
                if (trimmedLegacyKey != previous.apiKey.trim()) {
                    if (trimmedLegacyKey.isNotEmpty()) {
                        cleanedKeys[targetProvider] = trimmedLegacyKey
                    } else {
                        cleanedKeys.remove(targetProvider)
                    }
                }
                // Never mirror apiKey back into cleanedKeys[targetProvider] if caller cleared providerApiKeys[targetProvider].
            } else {
                // Provider switched: distinguish stale draft carryover from a newly typed apiKey.
                val explicitMapValue = settings.providerApiKeys[targetProvider]?.trim()
                val prevTargetMapValue = previous.providerApiKeys[targetProvider]?.trim()
                val mapEntryChanged = explicitMapValue != prevTargetMapValue
                val matchesAnotherProviderKey = trimmedLegacyKey.isNotEmpty() &&
                    previous.providerApiKeys.any { (p, v) -> p != targetProvider && v == trimmedLegacyKey }
                val legacyKeyChanged = trimmedLegacyKey.isNotEmpty() &&
                    trimmedLegacyKey != previous.apiKey.trim() &&
                    !matchesAnotherProviderKey

                when {
                    explicitMapValue != null && explicitMapValue.isEmpty() -> cleanedKeys.remove(targetProvider)
                    mapEntryChanged && !explicitMapValue.isNullOrEmpty() -> cleanedKeys[targetProvider] = explicitMapValue
                    legacyKeyChanged -> cleanedKeys[targetProvider] = trimmedLegacyKey
                    explicitMapValue != null -> cleanedKeys[targetProvider] = explicitMapValue
                    else -> cleanedKeys.remove(targetProvider)
                }
            }
        }

        val cleanedModels = settings.providerModels
            .mapValues { (provider, model) -> migrateRetiredModel(provider, model) }
            .filterValues { it.isNotBlank() }
            .toMutableMap()
        if (previous.provider == targetProvider) {
            if (settings.model.trim() != previous.model.trim()) {
                if (settings.model.isNotBlank()) {
                    cleanedModels[targetProvider] = migrateRetiredModel(targetProvider, settings.model)
                } else {
                    cleanedModels.remove(targetProvider)
                }
            }
        } else {
            val prevTargetModel = previous.providerModels[targetProvider]?.trim()
            val mapModelChanged = settings.providerModels[targetProvider]?.trim() != prevTargetModel
            val trimmedModel = settings.model.trim()
            val matchesAnotherProviderModel = trimmedModel.isNotEmpty() && (
                trimmedModel == targetProvider.defaultModel && !prevTargetModel.isNullOrEmpty() && prevTargetModel != trimmedModel ||
                    previous.providerModels.any { (p, v) -> p != targetProvider && v == trimmedModel } ||
                    ProviderType.entries.any { p -> p != targetProvider && p.defaultModel == trimmedModel }
                )
            val legacyModelChanged = trimmedModel.isNotEmpty() &&
                trimmedModel != previous.model.trim() &&
                !matchesAnotherProviderModel
            if (!mapModelChanged && legacyModelChanged) {
                cleanedModels[targetProvider] = migrateRetiredModel(targetProvider, trimmedModel)
            }
        }

        val cleanedBaseUrls = settings.providerBaseUrls
            .filterKeys { it != ProviderType.LOCAL_OFFLINE }
            .mapValues { it.value.trim() }
            .filterValues { it.isNotEmpty() }
            .toMutableMap()
        if (targetProvider != ProviderType.LOCAL_OFFLINE) {
            if (previous.provider == targetProvider) {
                if (settings.baseUrl.trim() != previous.baseUrl.trim()) {
                    if (settings.baseUrl.isNotBlank()) {
                        cleanedBaseUrls[targetProvider] = settings.baseUrl.trim()
                    } else {
                        cleanedBaseUrls.remove(targetProvider)
                    }
                }
            } else {
                val prevTargetUrl = previous.providerBaseUrls[targetProvider]?.trim()
                val mapUrlChanged = settings.providerBaseUrls[targetProvider]?.trim() != prevTargetUrl
                val trimmedUrl = settings.baseUrl.trim()
                val matchesAnotherProviderUrl = trimmedUrl.isNotEmpty() && (
                    trimmedUrl == targetProvider.defaultBaseUrl && !prevTargetUrl.isNullOrEmpty() && prevTargetUrl != trimmedUrl ||
                        previous.providerBaseUrls.any { (p, v) -> p != targetProvider && v == trimmedUrl } ||
                        ProviderType.entries.any { p -> p != targetProvider && p.defaultBaseUrl.isNotEmpty() && p.defaultBaseUrl == trimmedUrl }
                    )
                val legacyUrlChanged = trimmedUrl.isNotEmpty() &&
                    trimmedUrl != previous.baseUrl.trim() &&
                    !matchesAnotherProviderUrl
                if (!mapUrlChanged && legacyUrlChanged) {
                    cleanedBaseUrls[targetProvider] = trimmedUrl
                }
            }
        }

        val effectiveKeyForActive = cleanedKeys[targetProvider].orEmpty()
        val effectiveModelForActive = cleanedModels[targetProvider] ?: targetProvider.defaultModel
        val effectiveBaseUrlForActive = if (targetProvider == ProviderType.LOCAL_OFFLINE) {
            ""
        } else {
            cleanedBaseUrls[targetProvider] ?: targetProvider.defaultBaseUrl
        }

        val sanitizedFallbackOrder = settings.fallbackOrder
            .distinct()
            .ifEmpty { AiSettings.DEFAULT_FALLBACK_ORDER }

        val sanitized = settings.copy(
            provider = targetProvider,
            apiKey = effectiveKeyForActive,
            baseUrl = effectiveBaseUrlForActive,
            model = effectiveModelForActive,
            speechRate = sanitizeRate(settings.speechRate),
            maxSteps = settings.maxSteps.coerceIn(1, 30),
            systemPersona = settings.systemPersona.ifBlank { AiSettings.DEFAULT_SYSTEM_PERSONA },
            actionSpeed = sanitizeRate(settings.actionSpeed),
            screenWatchIntervalMs = settings.screenWatchIntervalMs.coerceIn(500L, 5000L),
            annotationTextColor = settings.annotationTextColor.trim().ifBlank { DEFAULT_ANNOTATION_TEXT_COLOR },
            annotationBgColor = settings.annotationBgColor.trim().ifBlank { DEFAULT_ANNOTATION_BG_COLOR },
            annotationAccentColor = settings.annotationAccentColor.trim().ifBlank { DEFAULT_ANNOTATION_ACCENT_COLOR },
            providerApiKeys = cleanedKeys.toMap(),
            providerModels = cleanedModels.toMap(),
            providerBaseUrls = cleanedBaseUrls.toMap(),
            fallbackOrder = sanitizedFallbackOrder,
            lastTaskCheckpoint = settings.lastTaskCheckpoint.trim(),
            activeNetworkMode = settings.activeNetworkMode.trim().ifBlank { "AUTO" }
        )

        val editor = prefs.edit()
            .putString(KEY_PROVIDER, sanitized.provider.name)
            .putString(KEY_BASE_URL, sanitized.baseUrl)
            .putString(KEY_MODEL, sanitized.model)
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
            .putBoolean(KEY_FALLBACK_ENABLED, sanitized.fallbackEnabled)
            .putString(KEY_FALLBACK_ORDER, sanitized.fallbackOrder.joinToString(",") { it.name })
            .putBoolean(KEY_ALLOW_REMOTE_SCREEN_UPLOAD, sanitized.allowRemoteScreenUpload)
            .putString(KEY_LISTENING_MODE, sanitized.listeningMode.name)
            .putString(KEY_SPEED_MODE, sanitized.speedMode.name)
            .putString(KEY_LAST_TASK_CHECKPOINT, sanitized.lastTaskCheckpoint)
            .putString(KEY_ACTIVE_NETWORK_MODE, sanitized.activeNetworkMode)

        var keepLegacyKeyForMigration = false
        val cryptoErrors = mutableListOf<String>()
        ProviderType.entries.forEach { p ->
            if (p != ProviderType.LOCAL_OFFLINE) {
                val key = cleanedKeys[p]
                val explicitlyCleared = (settings.providerApiKeys.containsKey(p) && settings.providerApiKeys[p].isNullOrBlank()) ||
                    (previous.provider == p && targetProvider == p && previous.apiKey.isNotBlank() && settings.apiKey.isBlank()) ||
                    (previous.provider == p && targetProvider == p && previous.providerApiKeys.containsKey(p) && !settings.providerApiKeys.containsKey(p))

                if (!key.isNullOrEmpty()) {
                    val storedRaw = prefs.getString(keyPrefFor(p), null)
                    val storedNeedsUpgrade = storedRaw != null && !storedRaw.startsWith(AndroidKeyStoreCipher.ENCRYPTED_PREFIX)
                    val unchanged = key == previous.providerApiKeys[p] &&
                        p !in failedDecryptProviders &&
                        p !in pendingEncryptProviders &&
                        storedRaw != null &&
                        !storedNeedsUpgrade
                    if (!unchanged) {
                        try {
                            val encrypted = cipher.encrypt(key)
                            if (encrypted.isEmpty() || encrypted.startsWith(AndroidKeyStoreCipher.FALLBACK_PREFIX)) {
                                pendingEncryptProviders.add(p)
                                if (p in pendingEncryptProviders && prefs.contains(KEY_API_KEY)) {
                                    keepLegacyKeyForMigration = true
                                }
                                cryptoErrors += "Encryption unavailable for ${p.displayName}; key kept in memory only."
                                safeLogW(TAG, "Refusing to persist unencrypted/fallback API key for ${p.name}")
                            } else {
                                editor.putString(keyPrefFor(p), encrypted)
                                failedDecryptProviders.remove(p)
                                pendingEncryptProviders.remove(p)
                            }
                        } catch (e: Exception) {
                            pendingEncryptProviders.add(p)
                            if (prefs.contains(KEY_API_KEY)) {
                                keepLegacyKeyForMigration = true
                            }
                            cryptoErrors += "Encryption failed for ${p.displayName} (${e.javaClass.simpleName}); key kept in memory only."
                            safeLogW(TAG, "Encryption failed for ${p.name}; preserving existing stored ciphertext: ${e.javaClass.simpleName}")
                        }
                    }
                } else {
                    // Never delete undecryptable ciphertext during an unrelated save().
                    if (p in failedDecryptProviders && !explicitlyCleared) {
                        // Intentionally leave prefs entry untouched for recovery after transient Keystore error.
                    } else {
                        editor.remove(keyPrefFor(p))
                        failedDecryptProviders.remove(p)
                        pendingEncryptProviders.remove(p)
                    }
                }
            }
            val model = cleanedModels[p]
            if (!model.isNullOrEmpty()) {
                editor.putString(modelPrefFor(p), model)
            } else {
                editor.remove(modelPrefFor(p))
            }
            val url = cleanedBaseUrls[p]
            if (!url.isNullOrEmpty()) {
                editor.putString(baseUrlPrefFor(p), url)
            } else {
                editor.remove(baseUrlPrefFor(p))
            }
        }

        // Only remove legacy plaintext api_key when no decrypt/encrypt failure requires preserving it.
        if (prefs.contains(KEY_API_KEY) && !keepLegacyKeyForMigration && !legacyDecryptFailed) {
            editor.remove(KEY_API_KEY)
        }

        _lastCryptoError = when {
            cryptoErrors.isNotEmpty() -> cryptoErrors.joinToString("; ")
            pendingEncryptProviders.isNotEmpty() ->
                "Pending secure encryption for: ${pendingEncryptProviders.joinToString { it.displayName }}"
            failedDecryptProviders.isNotEmpty() ->
                "Unable to decrypt stored API key(s) for: ${failedDecryptProviders.joinToString { it.displayName }}"
            legacyDecryptFailed ->
                "Unable to decrypt legacy stored API key; preserved for recovery."
            else -> null
        }

        editor.apply()
        _settings.value = sanitized
    }

    override fun resetToDefaults() {
        synchronized(lock) {
            failedDecryptProviders.clear()
            pendingEncryptProviders.clear()
            legacyDecryptFailed = false
            _lastCryptoError = null
            prefs.edit().clear().apply()
            cipher.deleteKey()
            _settings.value = defaultSettings()
        }
    }

    private fun loadFromPrefsLocked(): AiSettings {
        val migrationEditor = prefs.edit()
        var needsMigrationCommit = false
        failedDecryptProviders.clear()
        pendingEncryptProviders.clear()
        legacyDecryptFailed = false
        val cryptoErrors = mutableListOf<String>()

        // 1. Load encrypted per-provider API keys.
        val providerApiKeys = mutableMapOf<ProviderType, String>()
        ProviderType.entries.forEach { p ->
            if (p != ProviderType.LOCAL_OFFLINE) {
                val stored = prefs.getString(keyPrefFor(p), null)?.trim().orEmpty()
                if (stored.isNotEmpty()) {
                    val decrypted = try {
                        cipher.decrypt(stored).trim()
                    } catch (e: Exception) {
                        failedDecryptProviders.add(p)
                        cryptoErrors += "Failed to decrypt ${p.displayName} key (${e.javaClass.simpleName})"
                        safeLogW(TAG, "Decrypt threw for ${p.name}: ${e.javaClass.simpleName}")
                        ""
                    }

                    if (cipher.lastDecryptFailed || decrypted.isEmpty()) {
                        if (p !in failedDecryptProviders) {
                            failedDecryptProviders.add(p)
                            cryptoErrors += "Failed to decrypt ${p.displayName} key"
                        }
                    } else {
                        providerApiKeys[p] = decrypted
                        // Immediately upgrade any fallback ("plain:") or unprefixed legacy entry to encrypted storage.
                        if (!stored.startsWith(AndroidKeyStoreCipher.ENCRYPTED_PREFIX)) {
                            try {
                                val reEncrypted = cipher.encrypt(decrypted)
                                if (reEncrypted.isNotEmpty() && !reEncrypted.startsWith(AndroidKeyStoreCipher.FALLBACK_PREFIX)) {
                                    migrationEditor.putString(keyPrefFor(p), reEncrypted)
                                    needsMigrationCommit = true
                                } else {
                                    pendingEncryptProviders.add(p)
                                    cryptoErrors += "Could not re-encrypt legacy fallback key for ${p.displayName}"
                                }
                            } catch (e: Exception) {
                                pendingEncryptProviders.add(p)
                                cryptoErrors += "Could not re-encrypt legacy fallback key for ${p.displayName} (${e.javaClass.simpleName})"
                                safeLogW(TAG, "Re-encrypt failed for ${p.name}: ${e.javaClass.simpleName}")
                            }
                        }
                    }
                }
            }
        }

        // 2. Migrate legacy plaintext api_key if present.
        val legacyRawKey = prefs.getString(KEY_API_KEY, null)?.trim().orEmpty()
        val legacyPlainKey = if (legacyRawKey.isNotEmpty()) {
            val dec = try {
                cipher.decrypt(legacyRawKey).trim()
            } catch (e: Exception) {
                legacyDecryptFailed = true
                cryptoErrors += "Failed to decrypt legacy api_key (${e.javaClass.simpleName})"
                ""
            }
            if (cipher.lastDecryptFailed && !legacyDecryptFailed) {
                legacyDecryptFailed = true
                cryptoErrors += "Failed to decrypt legacy api_key"
            }
            dec
        } else {
            ""
        }

        val storedProviderName = prefs.getString(KEY_PROVIDER, null)
        val fallbackProvider = defaultProviderForKey(legacyPlainKey)
        val provider = storedProviderName
            ?.let { runCatching { ProviderType.valueOf(it) }.getOrNull() }
            ?: fallbackProvider

        if (prefs.contains(KEY_API_KEY)) {
            if (legacyPlainKey.isNotEmpty()) {
                val migrationTarget = if (provider != ProviderType.LOCAL_OFFLINE) {
                    provider
                } else {
                    ProviderType.GEMINI
                }
                if (!providerApiKeys.containsKey(migrationTarget)) {
                    try {
                        val encrypted = cipher.encrypt(legacyPlainKey)
                        if (encrypted.isNotEmpty() && !encrypted.startsWith(AndroidKeyStoreCipher.FALLBACK_PREFIX)) {
                            providerApiKeys[migrationTarget] = legacyPlainKey
                            migrationEditor.putString(keyPrefFor(migrationTarget), encrypted)
                            migrationEditor.remove(KEY_API_KEY)
                            needsMigrationCommit = true
                        } else {
                            providerApiKeys[migrationTarget] = legacyPlainKey
                            pendingEncryptProviders.add(migrationTarget)
                            cryptoErrors += "Encryption unavailable; legacy API key kept in memory pending secure migration"
                        }
                    } catch (e: Exception) {
                        providerApiKeys[migrationTarget] = legacyPlainKey
                        pendingEncryptProviders.add(migrationTarget)
                        cryptoErrors += "Encryption failed (${e.javaClass.simpleName}); legacy API key kept in memory pending secure migration"
                    }
                } else {
                    migrationEditor.remove(KEY_API_KEY)
                    needsMigrationCommit = true
                }
            } else if (!legacyDecryptFailed) {
                migrationEditor.remove(KEY_API_KEY)
                needsMigrationCommit = true
            }
        }

        // 3. Load & auto-migrate per-provider models.
        val providerModels = mutableMapOf<ProviderType, String>()
        ProviderType.entries.forEach { p ->
            val rawModel = prefs.getString(modelPrefFor(p), null)?.trim().orEmpty()
            if (rawModel.isNotEmpty()) {
                val migrated = migrateRetiredModel(p, rawModel)
                providerModels[p] = migrated
                if (migrated != rawModel) {
                    migrationEditor.putString(modelPrefFor(p), migrated)
                    needsMigrationCommit = true
                }
            }
        }

        val rawLegacyModel = prefs.getString(KEY_MODEL, null)?.trim().orEmpty()
        val activeModel = if (providerModels.containsKey(provider)) {
            providerModels.getValue(provider)
        } else if (rawLegacyModel.isNotEmpty()) {
            val migrated = migrateRetiredModel(provider, rawLegacyModel)
            providerModels[provider] = migrated
            if (migrated != rawLegacyModel) {
                migrationEditor.putString(KEY_MODEL, migrated)
                migrationEditor.putString(modelPrefFor(provider), migrated)
                needsMigrationCommit = true
            }
            migrated
        } else {
            provider.defaultModel
        }

        // 4. Load per-provider base URLs.
        val providerBaseUrls = mutableMapOf<ProviderType, String>()
        ProviderType.entries.forEach { p ->
            if (p != ProviderType.LOCAL_OFFLINE) {
                val rawUrl = prefs.getString(baseUrlPrefFor(p), null)?.trim().orEmpty()
                if (rawUrl.isNotEmpty()) {
                    providerBaseUrls[p] = rawUrl
                }
            }
        }

        val baseUrl = if (provider == ProviderType.LOCAL_OFFLINE) {
            ""
        } else {
            providerBaseUrls[provider]
                ?: prefs.getString(KEY_BASE_URL, null)?.trim()?.takeIf { it.isNotEmpty() }
                ?: provider.defaultBaseUrl
        }

        if (needsMigrationCommit) {
            migrationEditor.apply()
        }

        _lastCryptoError = cryptoErrors.takeIf { it.isNotEmpty() }?.joinToString("; ")

        val autonomyMode = prefs.getString(KEY_AUTONOMY_MODE, null)
            ?.let { runCatching { AutonomyMode.valueOf(it) }.getOrNull() }
            ?: AutonomyMode.BALANCED

        val language = prefs.getString(KEY_LANGUAGE, null)
            ?.let { runCatching { AssistantLanguage.valueOf(it) }.getOrNull() }
            ?: AssistantLanguage.AUTO_HINGLISH

        val listeningMode = prefs.getString(KEY_LISTENING_MODE, null)
            ?.let { runCatching { ListeningMode.valueOf(it) }.getOrNull() }
            ?: ListeningMode.PUSH_TO_TALK

        val speedMode = prefs.getString(KEY_SPEED_MODE, null)
            ?.let { runCatching { com.ansu.ai.core.model.ExecutionSpeedMode.valueOf(it) }.getOrNull() }
            ?: com.ansu.ai.core.model.ExecutionSpeedMode.AUTO

        val fallbackOrderRaw = prefs.getString(KEY_FALLBACK_ORDER, null).orEmpty()
        val fallbackOrder = fallbackOrderRaw
            .split(",")
            .mapNotNull { token ->
                val clean = token.trim()
                if (clean.isEmpty()) null else runCatching { ProviderType.valueOf(clean) }.getOrNull()
            }
            .distinct()
            .ifEmpty { AiSettings.DEFAULT_FALLBACK_ORDER }

        return AiSettings(
            provider = provider,
            apiKey = providerApiKeys[provider].orEmpty(),
            baseUrl = baseUrl,
            model = activeModel,
            voiceEnabled = prefs.getBoolean(KEY_VOICE_ENABLED, true),
            autoListen = prefs.getBoolean(KEY_AUTO_LISTEN, false),
            speechRate = sanitizeRate(prefs.getFloat(KEY_SPEECH_RATE, 1.0f)),
            autonomyMode = autonomyMode,
            autoMemory = prefs.getBoolean(KEY_AUTO_MEMORY, true),
            maxSteps = prefs.getInt(KEY_MAX_STEPS, 12).coerceIn(1, 30),
            systemPersona = prefs.getString(KEY_SYSTEM_PERSONA, null)
                ?.takeIf { it.isNotBlank() }
                ?: AiSettings.DEFAULT_SYSTEM_PERSONA,
            actionSpeed = sanitizeRate(prefs.getFloat(KEY_ACTION_SPEED, 1.0f)),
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
            manualTakeoverAutoPause = prefs.getBoolean(KEY_MANUAL_TAKEOVER_AUTO_PAUSE, true),
            providerApiKeys = providerApiKeys.toMap(),
            providerModels = providerModels.toMap(),
            providerBaseUrls = providerBaseUrls.toMap(),
            fallbackEnabled = prefs.getBoolean(KEY_FALLBACK_ENABLED, true),
            fallbackOrder = fallbackOrder,
            allowRemoteScreenUpload = prefs.getBoolean(KEY_ALLOW_REMOTE_SCREEN_UPLOAD, false),
            listeningMode = listeningMode,
            speedMode = speedMode,
            lastTaskCheckpoint = prefs.getString(KEY_LAST_TASK_CHECKPOINT, null)?.trim().orEmpty(),
            activeNetworkMode = prefs.getString(KEY_ACTIVE_NETWORK_MODE, null)?.trim()?.ifBlank { "AUTO" } ?: "AUTO"
        )
    }

    companion object {
        private const val TAG = "SettingsStore"
        const val PREFS_NAME = "ansu_settings"

        private fun sanitizeRate(value: Float, min: Float = 0.5f, max: Float = 2.0f, default: Float = 1.0f): Float =
            if (value.isFinite()) value.coerceIn(min, max) else default

        internal const val KEY_PROVIDER = "provider"
        internal const val KEY_API_KEY = "api_key"
        internal const val KEY_BASE_URL = "base_url"
        internal const val KEY_MODEL = "model"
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
        private const val KEY_FALLBACK_ENABLED = "fallback_enabled"
        private const val KEY_FALLBACK_ORDER = "fallback_order"
        private const val KEY_ALLOW_REMOTE_SCREEN_UPLOAD = "allow_remote_screen_upload"
        private const val KEY_LISTENING_MODE = "listening_mode"
        private const val KEY_SPEED_MODE = "speed_mode"
        private const val KEY_LAST_TASK_CHECKPOINT = "last_task_checkpoint"
        private const val KEY_ACTIVE_NETWORK_MODE = "active_network_mode"

        private const val DEFAULT_ANNOTATION_TEXT_COLOR = "#E6FBFF"
        private const val DEFAULT_ANNOTATION_BG_COLOR = "#E60F1420"
        private const val DEFAULT_ANNOTATION_ACCENT_COLOR = "#00E5FF"

        internal fun keyPrefFor(provider: ProviderType): String = "api_key_enc_${provider.name}"
        internal fun modelPrefFor(provider: ProviderType): String = "model_${provider.name}"
        internal fun baseUrlPrefFor(provider: ProviderType): String = "base_url_${provider.name}"

        fun defaultProviderForKey(apiKey: String): ProviderType =
            if (apiKey.isNotBlank()) ProviderType.GEMINI else ProviderType.LOCAL_OFFLINE

        fun defaultSettings(apiKey: String = ""): AiSettings {
            val provider = defaultProviderForKey(apiKey)
            val keyMap = if (apiKey.isNotBlank() && provider != ProviderType.LOCAL_OFFLINE) {
                mapOf(provider to apiKey.trim())
            } else {
                emptyMap()
            }
            return AiSettings(
                provider = provider,
                apiKey = apiKey.trim(),
                baseUrl = provider.defaultBaseUrl,
                model = provider.defaultModel,
                providerApiKeys = keyMap
            )
        }
    }
}
