package com.ansu.ai.core.metrics

import com.ansu.ai.core.model.ProviderHealth
import com.ansu.ai.core.model.ProviderType
import com.ansu.ai.core.model.RuntimeMetricsSnapshot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Lightweight, thread-safe runtime telemetry tracker.
 *
 * All latency values start as `null` until actually measured — zero fabricated values.
 * All mutations and snapshot publications are guarded by a single lock so snapshots
 * are never torn and counters never move backwards under concurrent access.
 */
object RuntimeMetrics {

    private const val UNSET = -1L

    private val stateLock = Any()

    private var appStartupMs: Long = UNSET
    private var lastVoiceLatencyMs: Long = UNSET
    private var lastLlmTtftMs: Long = UNSET
    private var lastLlmTotalMs: Long = UNSET
    private var lastCaptureMs: Long = UNSET
    private var framesCaptured: Long = 0L
    private var framesSkippedStatic: Long = 0L
    private var lastActionMs: Long = UNSET
    private var totalApiRequests: Long = 0L
    private var totalApiErrors: Long = 0L
    private var totalRateLimits: Long = 0L

    private val providerHealthMap = LinkedHashMap<ProviderType, ProviderHealth>()

    private val _snapshot = MutableStateFlow(RuntimeMetricsSnapshot())
    val snapshot: StateFlow<RuntimeMetricsSnapshot> = _snapshot.asStateFlow()

    fun recordStartup(durationMs: Long) {
        if (durationMs < 0L) return
        synchronized(stateLock) {
            appStartupMs = durationMs
            publishLocked()
        }
    }

    fun recordVoiceLatency(durationMs: Long) {
        if (durationMs < 0L) return
        synchronized(stateLock) {
            lastVoiceLatencyMs = durationMs
            publishLocked()
        }
    }

    fun recordLlmTtft(durationMs: Long) {
        if (durationMs < 0L) return
        synchronized(stateLock) {
            lastLlmTtftMs = durationMs
            publishLocked()
        }
    }

    fun recordLlmTotal(durationMs: Long) {
        if (durationMs < 0L) return
        synchronized(stateLock) {
            lastLlmTotalMs = durationMs
            publishLocked()
        }
    }

    fun recordCapture(durationMs: Long) {
        synchronized(stateLock) {
            if (durationMs >= 0L) {
                lastCaptureMs = durationMs
            }
            framesCaptured += 1L
            publishLocked()
        }
    }

    fun recordFrameSkippedStatic() {
        synchronized(stateLock) {
            framesSkippedStatic += 1L
            publishLocked()
        }
    }

    fun recordAction(durationMs: Long) {
        if (durationMs < 0L) return
        synchronized(stateLock) {
            lastActionMs = durationMs
            publishLocked()
        }
    }

    fun recordApiRequest(provider: ProviderType? = null) {
        synchronized(stateLock) {
            totalApiRequests += 1L
            if (provider != null && !providerHealthMap.containsKey(provider)) {
                providerHealthMap[provider] = ProviderHealth(provider = provider, status = "ACTIVE")
            }
            publishLocked()
        }
    }

    fun recordApiSuccess(provider: ProviderType, latencyMs: Long) {
        if (latencyMs < 0L) return
        synchronized(stateLock) {
            lastLlmTotalMs = latencyMs
            providerHealthMap[provider] = ProviderHealth(
                provider = provider,
                status = "HEALTHY",
                lastLatencyMs = latencyMs,
                lastError = null,
                rateLimitedUntilMs = 0L,
                consecutiveFailures = 0
            )
            publishLocked()
        }
    }

    fun recordApiError(provider: ProviderType, error: String, isRateLimit: Boolean = false, rateLimitedUntilMs: Long = 0L) {
        synchronized(stateLock) {
            totalApiErrors += 1L
            if (isRateLimit) {
                totalRateLimits += 1L
            }
            val existing = providerHealthMap[provider]
            val prevFailures = existing?.consecutiveFailures ?: 0
            providerHealthMap[provider] = ProviderHealth(
                provider = provider,
                status = if (isRateLimit) "RATE_LIMITED" else "ERROR",
                lastLatencyMs = existing?.lastLatencyMs,
                lastError = error.take(240),
                rateLimitedUntilMs = if (isRateLimit) rateLimitedUntilMs else (existing?.rateLimitedUntilMs ?: 0L),
                consecutiveFailures = prevFailures + 1
            )
            publishLocked()
        }
    }

    fun updateProviderHealth(health: ProviderHealth) {
        synchronized(stateLock) {
            providerHealthMap[health.provider] = health
            publishLocked()
        }
    }

    fun currentSnapshot(): RuntimeMetricsSnapshot = synchronized(stateLock) { buildSnapshotLocked() }

    fun reset() {
        synchronized(stateLock) {
            appStartupMs = UNSET
            lastVoiceLatencyMs = UNSET
            lastLlmTtftMs = UNSET
            lastLlmTotalMs = UNSET
            lastCaptureMs = UNSET
            framesCaptured = 0L
            framesSkippedStatic = 0L
            lastActionMs = UNSET
            totalApiRequests = 0L
            totalApiErrors = 0L
            totalRateLimits = 0L
            providerHealthMap.clear()
            publishLocked()
        }
    }

    private fun buildSnapshotLocked(): RuntimeMetricsSnapshot = RuntimeMetricsSnapshot(
        appStartupMs = appStartupMs.takeIf { it >= 0L },
        lastVoiceLatencyMs = lastVoiceLatencyMs.takeIf { it >= 0L },
        lastLlmTtftMs = lastLlmTtftMs.takeIf { it >= 0L },
        lastLlmTotalMs = lastLlmTotalMs.takeIf { it >= 0L },
        lastCaptureMs = lastCaptureMs.takeIf { it >= 0L },
        framesCaptured = framesCaptured,
        framesSkippedStatic = framesSkippedStatic,
        lastActionMs = lastActionMs.takeIf { it >= 0L },
        totalApiRequests = totalApiRequests,
        totalApiErrors = totalApiErrors,
        totalRateLimits = totalRateLimits,
        providerHealth = providerHealthMap.toMap()
    )

    private fun publishLocked() {
        _snapshot.value = buildSnapshotLocked()
    }
}
