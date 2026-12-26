# Performance Benchmark — Ansu AI (`v0.6.0-alpha`)

All measurements below are **actual observed values** from this Linux VM (Ubuntu 24.04, OpenJDK 21, Gradle 8.8). No fabricated on-device numbers are included.

## Version Progression Summary (`v0.4.0-alpha` → `v0.6.0-alpha`)

| Metric | `v0.4.0-alpha` | `v0.5.0-alpha` | `v0.5.1-alpha` | **`v0.6.0-alpha` (Current)** |
|---|---|---|---|---|
| Unit Tests (`testDebugUnitTest`) | `108/108` (11 suites) | `116/116` (12 suites) | `125/125` (13 suites) | **`134/134` (14 suites, `0` fail, `0` err, `0` skip)** |
| Lint Errors / Warnings (`lintDebug`) | `0` / `70` | `0` / `64` | `0` / `64` | **`0` / `64`** |
| `FloatingOrbView.onDraw` `DrawAllocation` | `4` warnings | `0` warnings | `0` warnings | **`0` warnings** |
| `SettingsScreen.kt` `DefaultLocale` | `2` warnings | `0` warnings | `0` warnings | **`0` warnings** |
| Debug APK (`app-debug.apk`) | `18,998,425` B | `18,705,608` B | `18,686,937` B | **`18,703,321` B** (~17.84 MiB) |
| Release R8 APK (`app-release-unsigned.apk`) | `1,861,728` B | `1,878,112` B | `1,878,112` B | **`1,894,496` B** (~1.81 MiB) |
| Simple command path (with API key set) | Cloud LLM round-trip | Local fast-path (0 LLM) | Local fast-path (0 LLM) | **Local fast-path (0 LLM calls)** |
| Tool schema payload (`TURBO`, `"Open Chrome"`) | 68 tools / `16,047` B | 15 tools / `3,102` B | 15 tools / `3,102` B | **15 tools / `3,102` B (`-80.7%`)** |
| SSE Streaming | None | Text-only (`tools.isEmpty()`) | Text-only + NVIDIA `reasoning_effort` | **Text + streaming `delta.tool_calls` + truncated-JSON retry** |
| OkHttp timeouts | `10s/45s/55s` | `10s/45s/55s` + pool | `30s` conn / `120s` read / `30s` write / `150s` call | **`30s` conn / `120s` read / `30s` write / `150s` call** |

## JVM Micro-Benchmarks (`SpeedOptimizationTest`, observed prior run, unchanged router)
- **`LocalCommandRouter.route()` (`n = 1,400` calls across 7 EN commands):**
  - Average: **`0.814 ms`**
  - p50: **`0.302 ms`**
  - p95: **`4.085 ms`** *(target `<100 ms` — **~24× faster** than target at p95)*
- **Dynamic tool schema subsetting:** `68` tools (`16,047` B) → `15` tools (`3,102` B), **`-80.7%`**.

## `v0.6.0-alpha` Per-Suite Unit Test Timings (`testDebugUnitTest`, `134/134` passed)

| Test Suite | Tests | Observed Time |
|---|---|---|
| `com.ansu.ai.CoreReliabilityTest` | `9/9` | `7.015s` |
| `com.ansu.ai.agent.SpeedOptimizationTest` | `8/8` | `1.390s` |
| `com.ansu.ai.agent.tools.ToolRegistryTest` | `4/4` | `0.627s` |
| `com.ansu.ai.agent.EndToEndAgentTest` | `5/5` | `0.478s` |
| `com.ansu.ai.accessibility.SensitiveDataRedactorTest` | `22/22` | `0.433s` |
| `com.ansu.ai.core.settings.SettingsStoreTest` | `18/18` | `0.329s` |
| `com.ansu.ai.agent.orchestrator.AgentOrchestratorTest` | `4/4` | `0.240s` |
| `com.ansu.ai.agent.llm.NvidiaAndOpenAiCompatTest` | `9/9` | `0.184s` |
| `com.ansu.ai.agent.local.LocalCommandRouterTest` | `10/10` | `0.115s` |
| `com.ansu.ai.studio.CodeStudioTest` | `8/8` | `0.071s` |
| `com.ansu.ai.data.MemoryExtractorTest` | `15/15` | `0.070s` |
| `com.ansu.ai.agent.safety.SafetyGuardianTest` | `9/9` | `0.031s` |
| `com.ansu.ai.docs.DocumentStudioTest` | `8/8` | `0.027s` |
| `com.ansu.ai.files.FileManagerTest` | `5/5` | `0.015s` |

## Build & Lint Verification (`v0.6.0-alpha`)
- Command: `gradle -p . --no-daemon --console=plain testDebugUnitTest lintDebug assembleDebug assembleRelease`
- Result: **`BUILD SUCCESSFUL in 1m 6s`** (`106` actionable tasks: `15` executed, `91` up-to-date; includes `lintVitalRelease`, `minifyReleaseWithR8`, `shrinkReleaseRes`).
- Lint warnings breakdown (`64` total, `0` errors): `GradleDependency` (39), `UnusedResources` (8), `SetTextI18n` (4), `AndroidGradlePluginVersion` (3), `ObsoleteSdkInt` (3), `InlinedApi` (2), `ModifierParameter` (2), `MonochromeLauncherIcon` (2), `SdCardPath` (1).

## On-Device Performance Targets (`NOT VERIFIED`)
This VM has no physical Android device, emulator, or `/dev/kvm`. All runtime targets below remain **`NOT VERIFIED`** until measured on a phone via the built-in **PERF** telemetry strip (`RuntimeMetrics`):

| Target | Status | Notes |
|---|---|---|
| Voice activity detection `<200 ms` | `NOT VERIFIED` | Requires real phone mic & `SpeechRecognizer` |
| Simple command routing `<100 ms` | `PASS` (JVM) / `NOT VERIFIED` (phone) | JVM p95 = **`4.085 ms`** (avg `0.814 ms`) |
| Local action dispatch `<200 ms` | `NOT VERIFIED` | Requires real phone `AccessibilityService` / intents |
| App-launch commands `~1–2 s` | `NOT VERIFIED` | Foreground polling `8 × 100 ms` added in `PhoneToolsExecutor` |
| First visible AI token `~1 s` | `NOT VERIFIED` | SSE streaming + streaming tool calls wired; depends on network & provider |
| UI animations `60 FPS` | `NOT VERIFIED` | Zero `DrawAllocation` warnings in `FloatingOrbView.onDraw` |
| RAM / CPU / battery consumption | `NOT VERIFIED` | FNV-1a frame-diff skipping & adaptive JPEG sizing implemented |
