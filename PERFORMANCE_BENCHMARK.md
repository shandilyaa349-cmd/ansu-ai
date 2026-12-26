# Performance Benchmark — Ansu AI (`v0.5.0-alpha`)

All measurements below are **actual observed values** from this Linux VM (Ubuntu 24.04, OpenJDK 21, Gradle 8.8). No synthetic or fabricated on-device numbers are included.

## Before vs. After Optimization Summary (`v0.4.0-alpha` → `v0.5.0-alpha`)

| Metric | Before (`v0.4.0-alpha`) | After (`v0.5.0-alpha`) | Change |
|---|---|---|---|
| Simple command path (with API key set) | Sequential DB + memory + snapshot + cloud LLM round-trip | **Deterministic fast-path** (`LocalCommandRouter` first, async persistence) | **0 LLM API calls** for supported simple commands |
| Context gather before LLM turn | Sequential (`addMessage` → `extract` → `searchMemories` → `getRecentMessages` → `snapshot`) | Parallel `coroutineScope { async { ... } }` | Concurrent I/O (wall time ≈ `max` instead of `sum`) |
| LLM tool schema payload (`TURBO` mode) | 68 tools (`16,047` B raw schema text) | **15 tools (`3,102` B)** | **`-80.7%` smaller** schema payload |
| LLM streaming (when `onToken != null` & no tools) | Full-response wait (no SSE) | **SSE streaming** (`streamGenerateContent?alt=sse`, OpenAI `stream: true`) | Real TTFT measured via `RuntimeMetrics.recordLlmTtft()` |
| OkHttp connection reuse & `Retry-After` | Default pool, hardcoded `1500ms` retry | `ConnectionPool(6, 5m)`, connect `10s` / write `15s` / read `45s` / call `55s`, `Retry-After` parsed | Connection reuse + cooldown-aware retry |
| Multi-provider fallback | None (single active provider) | Latency-sorted circuit-breaker fallback (skips cooling-down `429` providers, enforces `modelSupportsVision`) | Automatic healthy/fastest failover |
| `ScreenCaptureService` static frames | Allocated fresh `ARGB_8888` Bitmap + JPEG + Base64 every frame | 64-sample FNV-1a raw `ByteBuffer` diff skip + reusable padded Bitmap + reusable `ByteArrayOutputStream` | Static frames skipped before allocation/encode |
| `ScreenCaptureService` resolution / JPEG quality | Fixed `720px` / `q=60` | Adaptive: `540px` / `q=55` (`AUTO`/`TURBO`/`BAL`), `720px` / `q=65` (`DEEP`) | Smaller in-memory frames & faster encoding |
| Lint `DrawAllocation` (`FloatingOrbView.onDraw`) | **4 warnings** (2 `RadialGradient` + array allocs per frame) | **0 warnings** (cached shaders & arrays) | **-100% per-frame draw allocations** |
| Lint `DefaultLocale` (`SettingsScreen.kt`) | **2 warnings** | **0 warnings** (`Locale.US`) | **-100%** |
| Total Lint Errors / Warnings | `0` errors / `70` warnings | **`0` errors / `64` warnings** | **`-6` warnings** |
| Debug APK (`app-debug.apk`) | `18,998,425` bytes | **`18,705,608` bytes** | **`-292,817` bytes (-1.5%)** |
| Release R8 APK (`app-release-unsigned.apk`) | `1,861,728` bytes | **`1,878,112` bytes** (~1.79 MiB) | `+16,384` bytes (+0.9%; SSE, speed modes, telemetry UI) |
| Unit Tests (`testDebugUnitTest`) | `108/108` passed (11 suites) | **`116/116` passed (12 suites)** | `+8` new optimization & benchmark tests |

## JVM Micro-Benchmarks (`SpeedOptimizationTest`)
- **`LocalCommandRouter.route()` (`n = 1,400` calls across 7 EN commands):**
  - Average: **`0.814 ms`**
  - p50: **`0.302 ms`**
  - p95: **`4.085 ms`** *(target `<100 ms` — **~24× faster** than target at p95)*
- **Dynamic tool schema subsetting (`ToolRegistry().allDefinitions()`):**
  - Full (`DEEP`): `68` tools (`16,047` chars/bytes)
  - Fast (`TURBO`, `"Open Chrome"`): `15` tools (`3,102` chars/bytes) → **`80.7%` reduction**

## Per-Suite Unit Test Timings (`testDebugUnitTest`, 116/116 passed)

| Test Suite | Tests | Observed Time |
|---|---|---|
| `com.ansu.ai.agent.EndToEndAgentTest` | 5/5 | `4.757s` |
| `com.ansu.ai.agent.SpeedOptimizationTest` | 8/8 | `2.469s` |
| `com.ansu.ai.agent.tools.ToolRegistryTest` | 4/4 | `1.176s` |
| `com.ansu.ai.accessibility.SensitiveDataRedactorTest` | 22/22 | `0.466s` |
| `com.ansu.ai.agent.orchestrator.AgentOrchestratorTest` | 4/4 | `0.340s` |
| `com.ansu.ai.core.settings.SettingsStoreTest` | 18/18 | `0.280s` |
| `com.ansu.ai.data.MemoryExtractorTest` | 15/15 | `0.120s` |
| `com.ansu.ai.agent.local.LocalCommandRouterTest` | 10/10 | `0.112s` |
| `com.ansu.ai.studio.CodeStudioTest` | 8/8 | `0.060s` |
| `com.ansu.ai.docs.DocumentStudioTest` | 8/8 | `0.055s` |
| `com.ansu.ai.agent.safety.SafetyGuardianTest` | 9/9 | `0.041s` |
| `com.ansu.ai.files.FileManagerTest` | 5/5 | `0.009s` |

## Build Metrics
- Full verification (`gradle -p . --no-daemon --console=plain testDebugUnitTest lintDebug assembleDebug assembleRelease`): **`BUILD SUCCESSFUL in 4m 43s`** (`106` actionable tasks: `32` executed, `74` up-to-date).
- Remaining lint warning breakdown (`64` total, `0` errors): `GradleDependency` (39), `UnusedResources` (8), `SetTextI18n` (4), `AndroidGradlePluginVersion` (3), `ObsoleteSdkInt` (3), `InlinedApi` (2), `ModifierParameter` (2), `MonochromeLauncherIcon` (2), `SdCardPath` (1).

## Performance Targets — Real-Device Verification Status (`NOT VERIFIED`)
No physical Android device, emulator, or `/dev/kvm` is available in this VM, so on-device runtime targets remain **`NOT VERIFIED`** until measured on a real phone via the built-in **PERF** telemetry strip (`RuntimeMetrics`):

| Target | Status | Notes |
|---|---|---|
| Voice activity detection `<200 ms` | `NOT VERIFIED` | Requires real phone `SpeechRecognizer` / mic |
| Simple command routing `<100 ms` | `FIXED AND VERIFIED` (JVM) / `NOT VERIFIED` (phone) | Measured JVM p95 = **`4.085 ms`** (avg `0.814 ms`) |
| Local action dispatch `<200 ms` | `NOT VERIFIED` | Requires real phone `AccessibilityService` / intents |
| App-launch commands `~1–2 s` | `NOT VERIFIED` | Depends on device CPU, launcher, OS warm state |
| First visible AI token `~1 s` | `NOT VERIFIED` | SSE streaming implemented; depends on mobile network & provider queue |
| UI animations `60 FPS` | `NOT VERIFIED` (device) | All 4 `DrawAllocation` warnings eliminated in `FloatingOrbView.onDraw` |
| RAM / CPU / battery consumption | `NOT VERIFIED` | Frame-diff skipping & adaptive `540px/q55` implemented; measure on device |
