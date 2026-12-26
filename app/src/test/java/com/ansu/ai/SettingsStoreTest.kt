package com.ansu.ai.core.settings

import android.content.SharedPreferences
import com.ansu.ai.core.metrics.RuntimeMetrics
import com.ansu.ai.core.model.AiSettings
import com.ansu.ai.core.model.ListeningMode
import com.ansu.ai.core.model.ProviderType
import com.ansu.ai.core.model.migrateRetiredModel
import com.ansu.ai.core.model.modelSupportsVision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class SettingsStoreTest {

    /**
     * Deterministic reversible test cipher verifying SettingsStore invokes encrypt/decrypt
     * and never persists plaintext credentials.
     */
    private class ReversingTestCipher : SecretCipher {
        override fun encrypt(plaintext: String): String {
            if (plaintext.isEmpty()) return ""
            val encoded = Base64.getEncoder().encodeToString(plaintext.reversed().toByteArray(Charsets.UTF_8))
            return "testenc:$encoded"
        }

        override fun decrypt(ciphertext: String): String {
            if (ciphertext.isEmpty()) return ""
            return if (ciphertext.startsWith("testenc:")) {
                val raw = Base64.getDecoder().decode(ciphertext.removePrefix("testenc:"))
                String(raw, Charsets.UTF_8).reversed()
            } else {
                ciphertext
            }
        }
    }

    /**
     * Minimal in-memory SharedPreferences implementation for pure JVM tests.
     */
    private class FakeSharedPreferences(initial: Map<String, Any?> = emptyMap()) : SharedPreferences {
        val data = LinkedHashMap<String, Any?>(initial)

        override fun getAll(): MutableMap<String, *> = LinkedHashMap(data)
        override fun getString(key: String?, defValue: String?): String? =
            (data[key] as? String) ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (data[key] as? Set<String>)?.toMutableSet() ?: defValues
        override fun getInt(key: String?, defValue: Int): Int =
            (data[key] as? Int) ?: defValue
        override fun getLong(key: String?, defValue: Long): Long =
            (data[key] as? Long) ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float =
            (data[key] as? Float) ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean =
            (data[key] as? Boolean) ?: defValue
        override fun contains(key: String?): Boolean = data.containsKey(key)
        override fun edit(): SharedPreferences.Editor = FakeEditor(data)
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}

        private class FakeEditor(private val backing: MutableMap<String, Any?>) : SharedPreferences.Editor {
            private val pending = LinkedHashMap<String, Any?>()
            private val removals = mutableSetOf<String>()
            private var clearAll = false

            override fun putString(key: String?, value: String?) = apply { if (key != null) pending[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { if (key != null) pending[key] = values?.toSet() }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) pending[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) pending[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) pending[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) pending[key] = value }
            override fun remove(key: String?) = apply { if (key != null) removals.add(key) }
            override fun clear() = apply { clearAll = true }
            override fun commit(): Boolean {
                apply()
                return true
            }
            override fun apply() {
                if (clearAll) {
                    backing.clear()
                    clearAll = false
                }
                removals.forEach { backing.remove(it) }
                pending.forEach { (k, v) ->
                    if (v == null) backing.remove(k) else backing[k] = v
                }
                removals.clear()
                pending.clear()
            }
        }
    }

    @Test
    fun `legacy plaintext api key is migrated to encrypted per-provider storage and removed`() {
        val prefs = FakeSharedPreferences(
            mapOf(
                SettingsStore.KEY_PROVIDER to ProviderType.GEMINI.name,
                SettingsStore.KEY_API_KEY to "AIzaSyLegacySecretKey123",
                SettingsStore.KEY_MODEL to "gemini-2.0-flash"
            )
        )
        val cipher = ReversingTestCipher()
        val store = SettingsStore(prefs, cipher)

        val loaded = store.current()
        assertEquals(ProviderType.GEMINI, loaded.provider)
        assertEquals("AIzaSyLegacySecretKey123", loaded.apiKey)
        assertEquals("AIzaSyLegacySecretKey123", loaded.effectiveApiKey(ProviderType.GEMINI))
        assertEquals("gemini-3.5-flash-lite", loaded.model)
        assertEquals("gemini-3.5-flash-lite", loaded.effectiveModel(ProviderType.GEMINI))

        // Plaintext key MUST be removed after migration.
        assertFalse(prefs.contains(SettingsStore.KEY_API_KEY))
        val storedEncrypted = prefs.getString(SettingsStore.keyPrefFor(ProviderType.GEMINI), "")!!
        assertTrue(storedEncrypted.startsWith("testenc:"))
        assertNotEquals("AIzaSyLegacySecretKey123", storedEncrypted)
        assertEquals("AIzaSyLegacySecretKey123", cipher.decrypt(storedEncrypted))
    }

    @Test
    fun `retired 2025 models auto-upgrade across providers`() {
        assertEquals("gemini-3.5-flash-lite", migrateRetiredModel(ProviderType.GEMINI, "gemini-2.0-flash"))
        assertEquals("openai/gpt-oss-120b", migrateRetiredModel(ProviderType.GROQ, "llama-3.3-70b-versatile"))
        assertEquals("openrouter/free", migrateRetiredModel(ProviderType.OPENROUTER, "google/gemini-2.0-flash-exp:free"))
        assertEquals("gemini-3.8-flash", migrateRetiredModel(ProviderType.GEMINI, "gemini-3.8-flash"))

        val prefs = FakeSharedPreferences(
            mapOf(
                SettingsStore.KEY_PROVIDER to ProviderType.GROQ.name,
                SettingsStore.KEY_MODEL to "llama-3.3-70b-versatile",
                SettingsStore.modelPrefFor(ProviderType.OPENROUTER) to "google/gemini-2.0-flash-exp:free"
            )
        )
        val store = SettingsStore(prefs, ReversingTestCipher())
        assertEquals("openai/gpt-oss-120b", store.current().effectiveModel(ProviderType.GROQ))
        assertEquals("openrouter/free", store.current().effectiveModel(ProviderType.OPENROUTER))
    }

    @Test
    fun `switching provider never leaks previous provider api key`() {
        val prefs = FakeSharedPreferences()
        val cipher = ReversingTestCipher()
        val store = SettingsStore(prefs, cipher)

        // Configure Gemini key.
        store.save(
            store.current().copy(
                provider = ProviderType.GEMINI,
                apiKey = "gemini-only-secret",
                baseUrl = ProviderType.GEMINI.defaultBaseUrl,
                model = ProviderType.GEMINI.defaultModel
            )
        )
        assertEquals("gemini-only-secret", store.current().effectiveApiKey(ProviderType.GEMINI))
        assertEquals("", store.current().effectiveApiKey(ProviderType.GROQ))

        // Simulate switching provider while a stale UI draft still carries old apiKey text.
        store.save(
            store.current().copy(
                provider = ProviderType.GROQ,
                apiKey = "gemini-only-secret",
                baseUrl = ProviderType.GROQ.defaultBaseUrl,
                model = ProviderType.GROQ.defaultModel
            )
        )
        assertEquals(ProviderType.GROQ, store.current().provider)
        assertEquals("", store.current().apiKey)
        assertEquals("", store.current().effectiveApiKey(ProviderType.GROQ))
        assertEquals("gemini-only-secret", store.current().effectiveApiKey(ProviderType.GEMINI))
        assertNull(prefs.getString(SettingsStore.keyPrefFor(ProviderType.GROQ), null))
    }

    @Test
    fun `per-provider keys persist independently across reload`() {
        val prefs = FakeSharedPreferences()
        val cipher = ReversingTestCipher()
        val store = SettingsStore(prefs, cipher)

        store.save(
            AiSettings(
                provider = ProviderType.OPENROUTER,
                providerApiKeys = mapOf(
                    ProviderType.GEMINI to "g-key-1",
                    ProviderType.GROQ to "q-key-2",
                    ProviderType.OPENROUTER to "or-key-3"
                ),
                fallbackEnabled = false,
                fallbackOrder = listOf(ProviderType.OPENROUTER, ProviderType.LOCAL_OFFLINE),
                allowRemoteScreenUpload = true,
                listeningMode = ListeningMode.HANDS_FREE_AFTER_REPLY,
                lastTaskCheckpoint = "Open Chrome and search buyers"
            )
        )

        val reloaded = SettingsStore(prefs, cipher).current()
        assertEquals("g-key-1", reloaded.effectiveApiKey(ProviderType.GEMINI))
        assertEquals("q-key-2", reloaded.effectiveApiKey(ProviderType.GROQ))
        assertEquals("or-key-3", reloaded.effectiveApiKey(ProviderType.OPENROUTER))
        assertEquals("or-key-3", reloaded.apiKey)
        assertFalse(reloaded.fallbackEnabled)
        assertEquals(listOf(ProviderType.OPENROUTER, ProviderType.LOCAL_OFFLINE), reloaded.fallbackOrder)
        assertTrue(reloaded.allowRemoteScreenUpload)
        assertEquals(ListeningMode.HANDS_FREE_AFTER_REPLY, reloaded.listeningMode)
        assertEquals("Open Chrome and search buyers", reloaded.lastTaskCheckpoint)
    }

    @Test
    fun `clearing active provider key removes stored credential`() {
        val prefs = FakeSharedPreferences()
        val store = SettingsStore(prefs, ReversingTestCipher())

        store.save(store.current().copy(provider = ProviderType.GEMINI, apiKey = "temp-secret"))
        assertEquals("temp-secret", store.current().effectiveApiKey(ProviderType.GEMINI))

        store.save(store.current().copy(apiKey = ""))
        assertEquals("", store.current().apiKey)
        assertEquals("", store.current().effectiveApiKey(ProviderType.GEMINI))
        assertFalse(prefs.contains(SettingsStore.keyPrefFor(ProviderType.GEMINI)))
    }

    @Test
    fun `modelSupportsVision gates text-only and vision-capable models accurately`() {
        assertTrue(modelSupportsVision(ProviderType.GEMINI, "gemini-3.5-flash-lite"))
        assertTrue(modelSupportsVision(ProviderType.GROQ, "qwen/qwen3.8-27b"))
        assertFalse(modelSupportsVision(ProviderType.GROQ, "openai/gpt-oss-120b"))
        assertFalse(modelSupportsVision(ProviderType.GROQ, "llama-3.3-70b-versatile"))
        assertTrue(modelSupportsVision(ProviderType.OPENROUTER, "openrouter/free"))
        assertTrue(modelSupportsVision(ProviderType.OPENROUTER, "nvidia/nemotron-3.5-super-vl:free"))
        assertTrue(modelSupportsVision(ProviderType.OPENROUTER, "google/gemma-4-31b-it:free"))
        assertFalse(modelSupportsVision(ProviderType.OLLAMA, "llama3.2"))
        assertTrue(modelSupportsVision(ProviderType.OLLAMA, "llava"))
        assertFalse(modelSupportsVision(ProviderType.LOCAL_OFFLINE, "ansu-local-router"))
    }

    @Test
    fun `defaults keep remote screen upload off and enforce safe bounds`() {
        val defaults = AiSettings()
        assertFalse(defaults.allowRemoteScreenUpload)
        assertTrue(defaults.fallbackEnabled)
        assertEquals(ListeningMode.PUSH_TO_TALK, defaults.listeningMode)
        assertEquals("gemini-3.5-flash-lite", ProviderType.GEMINI.defaultModel)
        assertEquals("openai/gpt-oss-120b", ProviderType.GROQ.defaultModel)
        assertFalse(ProviderType.GROQ.supportsVision)
        assertEquals("openrouter/free", ProviderType.OPENROUTER.defaultModel)

        val prefs = FakeSharedPreferences()
        val store = SettingsStore(prefs, ReversingTestCipher())
        store.save(defaults.copy(speechRate = 9.0f, maxSteps = 999, actionSpeed = 0.05f, screenWatchIntervalMs = 50L))
        assertEquals(2.0f, store.current().speechRate, 0.001f)
        assertEquals(30, store.current().maxSteps)
        assertEquals(0.5f, store.current().actionSpeed, 0.001f)
        assertEquals(500L, store.current().screenWatchIntervalMs)
    }

    @Test
    fun `runtime metrics start unset and track real events`() {
        RuntimeMetrics.reset()
        val initial = RuntimeMetrics.currentSnapshot()
        assertNull(initial.appStartupMs)
        assertNull(initial.lastVoiceLatencyMs)
        assertNull(initial.lastLlmTtftMs)
        assertNull(initial.lastLlmTotalMs)
        assertNull(initial.lastCaptureMs)
        assertEquals(0L, initial.framesCaptured)
        assertEquals(0L, initial.framesSkippedStatic)

        RuntimeMetrics.recordStartup(420L)
        RuntimeMetrics.recordVoiceLatency(180L)
        RuntimeMetrics.recordCapture(32L)
        RuntimeMetrics.recordFrameSkippedStatic()
        RuntimeMetrics.recordApiRequest(ProviderType.GEMINI)
        RuntimeMetrics.recordApiError(ProviderType.GEMINI, "HTTP 429", isRateLimit = true, rateLimitedUntilMs = 12345L)
        RuntimeMetrics.recordApiSuccess(ProviderType.GROQ, 510L)

        val snap = RuntimeMetrics.currentSnapshot()
        assertEquals(420L, snap.appStartupMs)
        assertEquals(180L, snap.lastVoiceLatencyMs)
        assertEquals(32L, snap.lastCaptureMs)
        assertEquals(1L, snap.framesCaptured)
        assertEquals(1L, snap.framesSkippedStatic)
        assertEquals(1L, snap.totalApiRequests)
        assertEquals(1L, snap.totalApiErrors)
        assertEquals(1L, snap.totalRateLimits)
        assertEquals("RATE_LIMITED", snap.providerHealth[ProviderType.GEMINI]?.status)
        assertEquals("HEALTHY", snap.providerHealth[ProviderType.GROQ]?.status)
        assertEquals(510L, snap.providerHealth[ProviderType.GROQ]?.lastLatencyMs)
        RuntimeMetrics.reset()
    }

    @Test
    fun `concurrent update calls never lose updates`() {
        val prefs = FakeSharedPreferences()
        val store = SettingsStore(prefs, ReversingTestCipher())
        val threads = 8
        val iterations = 250
        val latch = java.util.concurrent.CountDownLatch(threads)
        val pool = java.util.concurrent.Executors.newFixedThreadPool(threads)

        try {
            repeat(threads) { t ->
                pool.submit {
                    try {
                        repeat(iterations) { i ->
                            store.update { prev ->
                                val next = if (prev.lastTaskCheckpoint.isEmpty()) {
                                    "t$t:$i"
                                } else {
                                    "${prev.lastTaskCheckpoint},t$t:$i"
                                }
                                prev.copy(lastTaskCheckpoint = next)
                            }
                        }
                    } finally {
                        latch.countDown()
                    }
                }
            }
            latch.await()
        } finally {
            pool.shutdownNow()
        }

        val count = store.current().lastTaskCheckpoint.split(",").filter { it.isNotEmpty() }.size
        assertEquals(threads * iterations, count)
    }

    @Test
    fun `transient decrypt failure preserves stored ciphertext across unrelated saves`() {
        val prefs = FakeSharedPreferences()
        val healthyCipher = ReversingTestCipher()
        val initialStore = SettingsStore(prefs, healthyCipher)
        initialStore.save(initialStore.current().copy(provider = ProviderType.GEMINI, apiKey = "precious-key"))
        val originalCiphertext = prefs.getString(SettingsStore.keyPrefFor(ProviderType.GEMINI), null)!!

        // Simulate transient Keystore decrypt failure returning empty + lastDecryptFailed = true.
        val failingCipher = object : SecretCipher {
            override var lastDecryptFailed: Boolean = false
            override fun encrypt(plaintext: String): String = healthyCipher.encrypt(plaintext)
            override fun decrypt(ciphertext: String): String {
                lastDecryptFailed = true
                return ""
            }
        }
        val reloaded = SettingsStore(prefs, failingCipher)
        assertTrue(reloaded.isEncryptionDegraded)
        assertTrue(reloaded.undecryptableProviders().contains(ProviderType.GEMINI))
        reloaded.update { it.copy(speechRate = 1.5f) }

        assertEquals(originalCiphertext, prefs.getString(SettingsStore.keyPrefFor(ProviderType.GEMINI), null))

        // Simulate throwing cipher on load (must not crash constructor).
        val throwingCipher = object : SecretCipher {
            override fun encrypt(plaintext: String): String = throw IllegalStateException("Keystore locked")
            override fun decrypt(ciphertext: String): String = throw IllegalStateException("Keystore locked")
        }
        val safeReload = SettingsStore(prefs, throwingCipher)
        assertTrue(safeReload.isEncryptionDegraded)
        assertEquals(originalCiphertext, prefs.getString(SettingsStore.keyPrefFor(ProviderType.GEMINI), null))
    }

    @Test
    fun `legacy plain fallback entry is re-encrypted immediately on load and encrypt failure refuses plaintext`() {
        val plainStored = AndroidKeyStoreCipher.FALLBACK_PREFIX +
            Base64.getEncoder().encodeToString("sk-plain-stored".toByteArray(Charsets.UTF_8))
        val prefs = FakeSharedPreferences(
            mapOf(
                SettingsStore.KEY_PROVIDER to ProviderType.GEMINI.name,
                SettingsStore.keyPrefFor(ProviderType.GEMINI) to plainStored
            )
        )
        val hybridCipher = object : SecretCipher {
            private val delegate = ReversingTestCipher()
            override fun encrypt(plaintext: String): String = delegate.encrypt(plaintext)
            override fun decrypt(ciphertext: String): String =
                if (ciphertext.startsWith(AndroidKeyStoreCipher.FALLBACK_PREFIX)) {
                    String(Base64.getDecoder().decode(ciphertext.removePrefix(AndroidKeyStoreCipher.FALLBACK_PREFIX)), Charsets.UTF_8)
                } else {
                    delegate.decrypt(ciphertext)
                }
        }
        val store = SettingsStore(prefs, hybridCipher)
        assertEquals("sk-plain-stored", store.current().effectiveApiKey(ProviderType.GEMINI))
        val upgraded = prefs.getString(SettingsStore.keyPrefFor(ProviderType.GEMINI), "")!!
        assertTrue("Expected re-encryption away from plain: got $upgraded", upgraded.startsWith("testenc:"))

        // Refusing plaintext downgrade when encrypt() throws.
        val failingEncCipher = object : SecretCipher {
            override fun encrypt(plaintext: String): String = throw IllegalStateException("Keystore down")
            override fun decrypt(ciphertext: String): String = hybridCipher.decrypt(ciphertext)
        }
        val degraded = SettingsStore(prefs, failingEncCipher)
        degraded.save(degraded.current().copy(provider = ProviderType.GROQ, apiKey = "gsk_never_plaintext"))
        assertTrue(degraded.isEncryptionDegraded)
        assertNull(prefs.getString(SettingsStore.keyPrefFor(ProviderType.GROQ), null))
        assertEquals(upgraded, prefs.getString(SettingsStore.keyPrefFor(ProviderType.GEMINI), null))
    }

    @Test
    fun `provider switch isolates model baseUrl and apiKey across LOCAL_OFFLINE and allows new key override`() {
        val prefs = FakeSharedPreferences()
        val store = SettingsStore(prefs, ReversingTestCipher())

        store.save(store.current().copy(provider = ProviderType.GEMINI, apiKey = "gem-secret-1"))
        // Switch GEMINI -> GROQ without editing model/baseUrl/apiKey.
        store.save(store.current().copy(provider = ProviderType.GROQ))
        assertEquals(ProviderType.GROQ.defaultModel, store.current().model)
        assertEquals(ProviderType.GROQ.defaultBaseUrl, store.current().baseUrl)
        assertEquals("", store.current().effectiveApiKey(ProviderType.GROQ))

        // Save old Groq key, switch away, then switch back with newly typed apiKey.
        store.save(store.current().copy(apiKey = "groq-old"))
        store.save(store.current().copy(provider = ProviderType.GEMINI))
        store.save(store.current().copy(provider = ProviderType.GROQ, apiKey = "groq-NEW"))
        assertEquals("groq-NEW", store.current().effectiveApiKey(ProviderType.GROQ))

        // Switch GEMINI -> LOCAL_OFFLINE -> GROQ (existing key) & OPENROUTER (no prior key) with stale Gemini key must NOT leak.
        store.save(store.current().copy(provider = ProviderType.GEMINI))
        store.save(store.current().copy(provider = ProviderType.LOCAL_OFFLINE))
        store.save(store.current().copy(provider = ProviderType.GROQ, apiKey = "gem-secret-1"))
        assertEquals("groq-NEW", store.current().effectiveApiKey(ProviderType.GROQ))

        store.save(store.current().copy(provider = ProviderType.LOCAL_OFFLINE))
        store.save(store.current().copy(provider = ProviderType.OPENROUTER, apiKey = "gem-secret-1"))
        assertEquals("", store.current().effectiveApiKey(ProviderType.OPENROUTER))

        // Clearing active provider key via providerApiKeys map must NOT mirror apiKey back.
        store.save(store.current().copy(provider = ProviderType.GROQ))
        store.save(store.current().copy(providerApiKeys = store.current().providerApiKeys - ProviderType.GROQ))
        assertEquals("", store.current().effectiveApiKey(ProviderType.GROQ))
        assertFalse(prefs.contains(SettingsStore.keyPrefFor(ProviderType.GROQ)))
    }

    @Test
    fun `legacy api_key is migrated to GEMINI when provider is LOCAL_OFFLINE`() {
        val prefs = FakeSharedPreferences(
            mapOf(
                SettingsStore.KEY_PROVIDER to ProviderType.LOCAL_OFFLINE.name,
                SettingsStore.KEY_API_KEY to "AIzaSyOrphanedKey"
            )
        )
        val store = SettingsStore(prefs, ReversingTestCipher())
        assertFalse(prefs.contains(SettingsStore.KEY_API_KEY))
        assertEquals("AIzaSyOrphanedKey", store.current().effectiveApiKey(ProviderType.GEMINI))
        assertEquals("", store.current().effectiveApiKey(ProviderType.LOCAL_OFFLINE))
        assertTrue(prefs.getString(SettingsStore.keyPrefFor(ProviderType.GEMINI), "")!!.startsWith("testenc:"))
    }

    @Test
    fun `nan speechRate and actionSpeed default safely and LOCAL_OFFLINE effectiveBaseUrl is empty`() {
        val prefs = FakeSharedPreferences()
        val store = SettingsStore(prefs, ReversingTestCipher())
        store.save(store.current().copy(speechRate = Float.NaN, actionSpeed = Float.NaN))
        assertEquals(1.0f, store.current().speechRate, 0.001f)
        assertEquals(1.0f, store.current().actionSpeed, 0.001f)

        val dirty = AiSettings(
            provider = ProviderType.LOCAL_OFFLINE,
            baseUrl = "https://evil.example.com",
            providerBaseUrls = mapOf(ProviderType.LOCAL_OFFLINE to "https://evil-map.example.com")
        )
        assertEquals("", dirty.effectiveBaseUrl(ProviderType.LOCAL_OFFLINE))
    }

    @Test
    fun `modelSupportsVision matrix gates vision and non-vision models accurately`() {
        // Positive vision cases
        assertTrue(modelSupportsVision(ProviderType.OLLAMA, "llama3.2-vision"))
        assertTrue(modelSupportsVision(ProviderType.OLLAMA, "llama3.2-vision:11b"))
        assertTrue(modelSupportsVision(ProviderType.OLLAMA, "qwen2.5-vl:7b"))
        assertTrue(modelSupportsVision(ProviderType.OLLAMA, "qwen2.5vl:7b"))
        assertTrue(modelSupportsVision(ProviderType.OLLAMA, "deepseek-r1-vision"))
        assertTrue(modelSupportsVision(ProviderType.OPENAI_COMPATIBLE, "qwen2.5-vl-7b-instruct"))

        // Negative text/audio/embedding/live cases
        assertFalse(modelSupportsVision(ProviderType.GROQ, "qwen/qwen3.8-27b-text-only"))
        assertFalse(modelSupportsVision(ProviderType.OPENROUTER, "some-org/devl:free"))
        assertFalse(modelSupportsVision(ProviderType.GEMINI, "gemini-embedding-001"))
        assertFalse(modelSupportsVision(ProviderType.GEMINI, "gemini-2.5-flash-preview-tts"))
        assertFalse(modelSupportsVision(ProviderType.GEMINI, "gemini-live-1"))
        assertFalse(modelSupportsVision(ProviderType.OPENAI_COMPATIBLE, "gpt-4o-mini-transcribe"))
        assertFalse(modelSupportsVision(ProviderType.OLLAMA, "qwen2.5:7b"))
        assertFalse(modelSupportsVision(ProviderType.GEMINI, ""))
        assertFalse(ProviderType.GEMINI.presetModels.contains("gemini-live-1"))
    }

    @Test
    fun `runtime metrics ignore negative api latency and publish monotonic consistent snapshots`() {
        RuntimeMetrics.reset()
        RuntimeMetrics.recordApiSuccess(ProviderType.GEMINI, -500L)
        assertNull(RuntimeMetrics.currentSnapshot().lastLlmTotalMs)
        assertNull(RuntimeMetrics.currentSnapshot().providerHealth[ProviderType.GEMINI])

        val threads = 4
        val iterations = 500
        val latch = java.util.concurrent.CountDownLatch(threads)
        val pool = java.util.concurrent.Executors.newFixedThreadPool(threads)
        val errors = java.util.concurrent.atomic.AtomicInteger(0)

        try {
            repeat(threads) { idx ->
                pool.submit {
                    try {
                        var lastReq = 0L
                        var lastCap = 0L
                        repeat(iterations) {
                            RuntimeMetrics.recordApiRequest(ProviderType.GEMINI)
                            if (idx % 2 == 0) {
                                RuntimeMetrics.recordApiError(ProviderType.GEMINI, "err")
                            }
                            RuntimeMetrics.recordCapture(10L)
                            val snap = RuntimeMetrics.currentSnapshot()
                            if (snap.totalApiRequests < lastReq || snap.framesCaptured < lastCap) {
                                errors.incrementAndGet()
                            }
                            if (snap.totalApiErrors > snap.totalApiRequests) {
                                errors.incrementAndGet()
                            }
                            if (snap.lastCaptureMs != null && snap.framesCaptured == 0L) {
                                errors.incrementAndGet()
                            }
                            lastReq = snap.totalApiRequests
                            lastCap = snap.framesCaptured
                        }
                    } finally {
                        latch.countDown()
                    }
                }
            }
            latch.await()
        } finally {
            pool.shutdownNow()
        }

        assertEquals(0, errors.get())
        val finalSnap = RuntimeMetrics.currentSnapshot()
        assertEquals((threads * iterations).toLong(), finalSnap.totalApiRequests)
        assertEquals((threads * iterations).toLong(), finalSnap.framesCaptured)
        assertTrue(finalSnap.totalApiErrors <= finalSnap.totalApiRequests)
        RuntimeMetrics.reset()
    }

    @Test
    fun `failed encrypt keeps degraded flag across unrelated saves and preserves legacy key`() {
        var failEncrypt = false
        val prefs = FakeSharedPreferences(
            mapOf(
                SettingsStore.KEY_PROVIDER to ProviderType.GEMINI.name,
                SettingsStore.KEY_API_KEY to "AIzaSyLegacyAtRisk1234567890"
            )
        )
        val flakyCipher = object : SecretCipher {
            private val delegate = ReversingTestCipher()
            override fun encrypt(plaintext: String): String {
                if (failEncrypt) throw IllegalStateException("Keystore unavailable")
                return delegate.encrypt(plaintext)
            }
            override fun decrypt(ciphertext: String): String = delegate.decrypt(ciphertext)
        }

        // Legacy key present while encrypt() fails: must keep KEY_API_KEY and remain degraded.
        failEncrypt = true
        val store = SettingsStore(prefs, flakyCipher)
        assertTrue(store.isEncryptionDegraded)
        assertEquals("AIzaSyLegacyAtRisk1234567890", store.current().effectiveApiKey(ProviderType.GEMINI))
        assertTrue(prefs.contains(SettingsStore.KEY_API_KEY))

        // Unrelated save while encrypt() still failing must NOT clear degraded or wipe KEY_API_KEY.
        store.update { it.copy(speechRate = 1.3f) }
        assertTrue(store.isEncryptionDegraded)
        assertTrue(prefs.contains(SettingsStore.KEY_API_KEY))

        // Once Keystore recovers, next save migrates & encrypts and clears degraded state.
        failEncrypt = false
        store.update { it.copy(speechRate = 1.4f) }
        assertFalse(store.isEncryptionDegraded)
        assertFalse(prefs.contains(SettingsStore.KEY_API_KEY))
        assertNotNull(prefs.getString(SettingsStore.keyPrefFor(ProviderType.GEMINI), null))
    }

    @Test
    fun `provider switch via LOCAL_OFFLINE does not leak model or baseUrl and tightened vision check rejects realtime and claude-2`() {
        val prefs = FakeSharedPreferences()
        val store = SettingsStore(prefs, ReversingTestCipher())

        store.save(
            store.current().copy(
                provider = ProviderType.OLLAMA,
                baseUrl = "http://127.0.0.1:11434",
                model = "llama3.2"
            )
        )
        store.save(
            store.current().copy(
                provider = ProviderType.GROQ,
                model = "qwen/qwen3.8-27b",
                baseUrl = ProviderType.GROQ.defaultBaseUrl
            )
        )
        // Switch GROQ -> LOCAL_OFFLINE -> GEMINI with stale draft carrying Ollama URL.
        store.save(store.current().copy(provider = ProviderType.LOCAL_OFFLINE, baseUrl = "", model = "ansu-local-router"))
        store.save(store.current().copy(provider = ProviderType.GEMINI, baseUrl = "http://127.0.0.1:11434", model = "llama3.2"))
        assertEquals(ProviderType.GEMINI.defaultBaseUrl, store.current().effectiveBaseUrl(ProviderType.GEMINI))
        assertEquals(ProviderType.GEMINI.defaultModel, store.current().effectiveModel(ProviderType.GEMINI))

        // Switching back to GROQ with its default model string must NOT clobber saved custom model.
        store.save(
            store.current().copy(
                provider = ProviderType.GROQ,
                model = ProviderType.GROQ.defaultModel,
                baseUrl = ProviderType.GROQ.defaultBaseUrl
            )
        )
        assertEquals("qwen/qwen3.8-27b", store.current().effectiveModel(ProviderType.GROQ))

        // Tightened vision checks.
        assertFalse(modelSupportsVision(ProviderType.OPENAI_COMPATIBLE, "gpt-4o-realtime-preview"))
        assertFalse(modelSupportsVision(ProviderType.OPENROUTER, "allenai/olmo-4.1-text"))
        assertFalse(modelSupportsVision(ProviderType.OPENROUTER, "anthropic/claude-2.1"))
        assertTrue(modelSupportsVision(ProviderType.OPENAI_COMPATIBLE, "gpt-4.1-mini"))
    }
}
