# Performance Benchmark — Ansu AI (`v0.4.0-alpha`)

All measurements below are **actual observed values** from this Linux VM (Ubuntu 24.04, OpenJDK 21, Gradle 8.8). No synthetic or invented on-device numbers are included.

## APK Size Comparison

| Artifact | Baseline `v0.3.0-alpha` | Current `v0.4.0-alpha` | Delta |
|---|---|---|---|
| Debug APK (`app-debug.apk`) | `18,751,521` bytes (~17.88 MiB) | `18,998,425` bytes (~18.12 MiB) | `+246,904` bytes (+1.3%, added Keystore vault, `RuntimeMetrics`, Downloads search, linear scanners) |
| Release R8 APK (`app-release-unsigned.apk`) | *Not built in v0.3.0* | **`1,861,728` bytes (~1.78 MiB)** | **-90.2% vs. debug APK** (R8 minify + `shrinkReleaseRes` + proto/resource optimization) |

## JVM Test Suite Timing (`testDebugUnitTest`, 108 tests)

| Test Suite | Tests | Observed Time |
|---|---|---|
| `com.ansu.ai.agent.EndToEndAgentTest` | 5/5 | `5.603s` |
| `com.ansu.ai.agent.tools.ToolRegistryTest` | 4/4 | `1.065s` |
| `com.ansu.ai.accessibility.SensitiveDataRedactorTest` | 22/22 *(includes 25 KB–60 KB stress tests)* | `0.872s` |
| `com.ansu.ai.agent.orchestrator.AgentOrchestratorTest` | 4/4 | `0.856s` |
| `com.ansu.ai.core.settings.SettingsStoreTest` | 18/18 *(includes multithreaded race probes)* | `0.385s` |
| `com.ansu.ai.agent.local.LocalCommandRouterTest` | 10/10 | `0.213s` |
| `com.ansu.ai.data.MemoryExtractorTest` | 15/15 | `0.102s` |
| `com.ansu.ai.studio.CodeStudioTest` | 8/8 | `0.079s` |
| `com.ansu.ai.agent.safety.SafetyGuardianTest` | 9/9 | `0.075s` |
| `com.ansu.ai.docs.DocumentStudioTest` | 8/8 | `0.063s` |
| `com.ansu.ai.files.FileManagerTest` | 5/5 | `0.013s` |

## Build & Lint Metrics
- Full clean-ish build (`testDebugUnitTest lintDebug assembleDebug assembleRelease`): **`4m 38s`** (`106` actionable tasks: `32` executed, `74` up-to-date).
- Unused dependency removed: `okhttp-logging` eliminated from APK dependency graph.
- `SensitiveDataRedactor` worst-case complexity: reduced from exponential/recursive `StackOverflowError` (>2 KB) to **linear O(n) time / O(1) call-stack depth** (verified on 25 KB JSON, 25 KB quoted assignment, 10 KB spaced digits, and 60 KB dotted text in `<0.9s` total across all 22 tests).

## On-Device Metrics — `NOT VERIFIED`
Cold startup time, live `SpeechRecognizer` latency, real-network LLM TTFT, `MediaProjection` FPS/RAM/CPU, battery drain, and Compose frame jank **cannot be measured in this VM** (no physical device / emulator / `/dev/kvm`). `core/metrics/RuntimeMetrics.kt` is built and ready to capture these metrics transparently once installed on a real phone.
