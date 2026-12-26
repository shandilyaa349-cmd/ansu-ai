# Project: Ansu AI (`ansu-ai`) — Full Audit, Repair, Optimization & Readiness

**Repository**: `/home/antigravity/shandilyaa349-cmd/ansu-ai` (package `com.ansu.ai`, baseline commit `9b0b247`)
**Reference**: OpenAI Skydive (`https://openai.com/index/meet-skydive/`, confirmed facts in `.agents/teamwork/orchestrator/SKYDIVE_FACTS.md`) + Android-specific requirements in `.agents/teamwork/ORIGINAL_REQUEST.md`
**Environment**: Linux VM (Ubuntu 24.04), OpenJDK 21.0.13, Gradle 8.8, Android SDK platforms 34/35/36, build-tools 33.0.2/34.0.0/35.0.0. **No physical Android device, no `emulator` binary, no `/dev/kvm`.** All on-device/runtime features must be honestly labeled `NOT VERIFIED` where runtime execution cannot occur.

---

## Architecture

Ansu AI is a standalone Kotlin + Jetpack Compose Android AI assistant (no desktop/PC/USB/root required) structured in a clean single-module (`:app`) architecture:

```
UI Layer (Compose + Material 3)
  MainActivity (6-tab Keep-Alive host + Status/Metrics Dashboard)
  Screens: Assistant, Browser, Studio, Memory, Setup, Settings
  Overlay: FloatingAssistantService (orb + expandable chat/progress drawer + controls)
           FloatingOrbView (9-state animated companion incl. SUCCESS, cached shaders)
           AnnotationOverlayManager (non-touchable CIRCLE/RECT/ARROW/LABEL/RIPPLE/CURSOR)
           OverlayBridge (process-wide StateFlow event bus + real telemetry)

DI & Orchestration Core
  AnsuApp → AppContainer (8-step guided openAssistant(), lifecycle-safe singleton)
  AgentOrchestrator (9-stage Observe→Understand→Plan→Validate→Execute→Observe→Verify→Recover→Continue)
  SafetyGuardian (risk classification, approval timeout, prompt-injection defense, single-word verb gating)
  LocalCommandRouter (offline EN/HI/Hinglish NLP + direct stop/pause/resume/continue control)
  ToolRegistry (67+ typed tools with dynamic subset routing & schema validation)
  PerformanceTracker (real measured startup, voice, LLM, capture, action & network telemetry)

AI & Intelligence Layer
  MultiProviderLlmClient (Gemini, Groq, OpenRouter, OpenAI-Compat, Ollama, Local Offline)
  - Real SSE streaming, IOException wrapping, Retry-After backoff, circuit breaker
  - Per-provider Keystore-encrypted API keys & model capability routing (vision vs text)
  - Dynamic tool filtering, image pruning, Gemini x-goog-api-key header, free-tier 2026 models

Device & Platform Engines
  VoiceEngine (EN/HI/Hinglish STT/TTS, N-best, offline fallback, audio focus, listening modes, barge-in)
  ScreenCaptureService (MediaProjection w/ frame-diff skip, bitmap reuse, rotation handling, idle throttle)
  AnsuAccessibilityService (UI tree, redacted nodes, gestures, clipboard restore, API-safe submit, scaled grace)
  SensitiveDataRedactor (EN + Devanagari secrets, Luhn card validation)
  PhoneToolsExecutor (apps, intents, verified launches, honest alarm/timer messages, Termux)
  FileManagerEngine (workspace + MediaStore Downloads search)
  DocumentStudioEngine (DOCX/XLSX/PPTX/PDF w/ wrapped titles, CSV/HTML/MD/TXT)
  AgentBrowserEngine (WebView + DDG research w/ error surfacing, size caps, strict mixed content)
  CodeStudioEngine (multi-file workspace, preview bundler w/ safe WebView guard, ZIP export)

Persistence & Security
  SettingsStore (Android Keystore AES-256-GCM per-provider API key vault + safe migrations)
  AnsuDatabase (Room v1, exportSchema=true, no destructive fallback, backup-excluded)
  MemoryRepositoryImpl (SQLite memory, redacted audit logs with retention pruning, macro steps execution)
  network_security_config.xml (TLS default; cleartext scoped to localhost/127.0.0.1)
  backup_rules.xml & data_extraction_rules.xml (excludes prefs, DB, DB-wal/shm, workspace)
```

---

## Feature Inventory

Every feature from `ORIGINAL_REQUEST.md` (Steps 1–13) and Survey findings is assigned to a milestone (NONE unassigned).

| # | Feature | Source / Class | Milestone | Status |
|---|---------|----------------|-----------|--------|
| 1 | Full Source Code Audit (architecture, dead buttons, mocks, root causes) | Step 1 | Survey (Done) → M6 report | DONE (reports in M6) |
| 2 | Skydive Feature Comparison Matrix (29 features + confirmed vs Android-only) | Step 2 (`SKYDIVE_FACTS.md`) | Survey (Done) → M6 report | DONE (report in M6) |
| 3 | Real-time screen vision (`MediaProjection` + Accessibility fallback) | Step 2 #1 (`CONFIRMED_SKYDIVE`) | M4 | PLANNED |
| 4 | Continuous screen understanding (frame-diff, rotation, closed-loop updates) | Step 2 #2 (`CONFIRMED_SKYDIVE`) | M4 | PLANNED |
| 5 | Real-time voice conversation (turn-based STT/TTS + streaming + clear free-tier limit note) | Step 2 #3 (`CONFIRMED_SKYDIVE`) | M3 | PLANNED |
| 6 | Natural language instruction following (EN/HI/Hinglish + LLM) | Step 2 #4 (`CONFIRMED_SKYDIVE`) | M2, M3 | PLANNED |
| 7 | Automatic clicking and typing (submit fix, clipboard restore, stale-node guard) | Step 2 #5 (`CONFIRMED_SKYDIVE`) | M3 | PLANNED |
| 8 | Automatic scrolling and swiping (scaled speed, stuck-loop detection) | Step 2 #6 (`CONFIRMED_SKYDIVE`) | M3, M2 | PLANNED |
| 9 | Opening and switching applications (aliases, next app, launch verification) | Step 2 #7 (`CONFIRMED_SKYDIVE`) | M3 | PLANNED |
| 10 | Device navigation (Back, Home, Recents, Notifications, Lock) | Step 2 #8 (`ANDROID_USER_REQUEST`) | M3 | PLANNED |
| 11 | Multi-step task execution (9-stage loop, image pruning, recovery, checkpoint) | Step 2 #9 (`CONFIRMED_SKYDIVE`) | M2 | PLANNED |
| 12 | Live screen annotations (fix RECT coord bug, false-success fix, static redraw optimization) | Step 2 #10 (`CONFIRMED_SKYDIVE`) | M2, M4 | PLANNED |
| 13 | Context-aware intelligence (redacted UI + HI/Hinglish vision hints + memory) | Step 2 #11 (`CONFIRMED_SKYDIVE`) | M2, M1 | PLANNED |
| 14 | Real-time interruption & instruction correction (direct stop/pause/resume + voice barge-in) | Step 2 #12 (`CONFIRMED_SKYDIVE`) | M2, M3, M4 | PLANNED |
| 15 | Adjustable action speed (`0.5×–2.0×` + scaled takeover grace window) | Step 2 #13 (`CONFIRMED_SKYDIVE`) | M3, M4 | PLANNED |
| 16 | Voice and text interaction seamlessly in session & overlay | Step 2 #14 (`CONFIRMED_SKYDIVE`) | M3, M4, M5 | PLANNED |
| 17 | Custom instructions (`systemPersona` + language + autonomy rules) | Step 2 #15 (`PARTIAL_SKYDIVE`) | M1, M2, M5 | PLANNED |
| 18 | Conversation & task memory (Room, backup exclusion, redacted audit logs, macro execution, safe migrations) | Step 2 #16 (`ANDROID_USER_REQUEST`) | M1, M2 | PLANNED |
| 19 | Intelligent planning & reasoning (schema validation, dynamic tool subset, turn alternation) | Step 2 #17 (`CONFIRMED_SKYDIVE`) | M2 | PLANNED |
| 20 | Multimodal understanding (capability-gated vision routing; never send image to text-only model) | Step 2 #18 (`CONFIRMED_SKYDIVE`) | M1, M2 | PLANNED |
| 21 | Automatic error detection & recovery (IOException wrap, Retry-After, fallback chain, circuit breaker) | Step 2 #19 (`PARTIAL_SKYDIVE`) | M2 | PLANNED |
| 22 | Live task progress (in-overlay expandable progress + AssistantScreen + Dashboard) | Step 2 #20 (`PARTIAL_SKYDIVE`) | M4, M5 | PLANNED |
| 23 | Manual takeover (scaled grace window, aligned subtitle, explicit button) | Step 2 #21 (`CONFIRMED_SKYDIVE`) | M3, M4 | PLANNED |
| 24 | Pause, resume, instant stop (real wired voice & button commands, approval timeout) | Step 2 #22 (`CONFIRMED_SKYDIVE` stop / `PARTIAL` pause) | M2, M4 | PLANNED |
| 25 | Website browsing & research (WebView tab keep-alive, mount race, error surfacing, size cap, mixed content) | Step 2 #23 (`ANDROID_USER_REQUEST`) | M3, M5 | PLANNED |
| 26 | File & folder management (workspace + `MediaStore` Downloads search, share/download tools) | Step 2 #24 (`ANDROID_USER_REQUEST`) | M3, M2 | PLANNED |
| 27 | Coding & app development studio (Termux launch/tool, safe WebView preview guard, tab keep-alive) | Step 2 #25 (`ANDROID_USER_REQUEST`) | M3, M2, M5 | PLANNED |
| 28 | Document, spreadsheet & presentation creation (fix PPT JSON escaping, PDF title wrapping, download/share tools) | Step 2 #26 (`ANDROID_USER_REQUEST`) | M3, M2 | PLANNED |
| 29 | Supported email & messaging workflows (intents + mandatory HIGH confirmation + honest status) | Step 2 #27 (`CONFIRMED_SKYDIVE` review pause) | M2, M3 | PLANNED |
| 30 | Multi-application workflows (cold-launch wait, macro `stepsJson` execution) | Step 2 #28 (`CONFIRMED_SKYDIVE`) | M2, M3 | PLANNED |
| 31 | Fast response & execution (SSE streaming, shader caching, bitmap reuse, frame-diff, R8, dep cleanup) | Step 2 #29 (`CONFIRMED_SKYDIVE`) | M1, M2, M4, M5 | PLANNED |
| 32 | 8-step guided `Open Assistant` startup & permissions + `START_STICKY`/FGS/`onDestroy` fixes | Step 3 (`ANDROID_USER_REQUEST`) | M4, M5 | PLANNED |
| 33 | Animated floating AI character (`SUCCESS` state, expandable chat/progress drawer, no Skydive branding) | Step 4 (`ANDROID_USER_REQUEST`) | M1, M4, M5 | PLANNED |
| 34 | Voice control EN/HI/Hinglish (all 12 Step 5 commands, N-best, offline fallback, TTS locale fix, audio focus, listening modes) | Step 5 (`ANDROID_USER_REQUEST`) | M1, M2, M3 | PLANNED |
| 35 | Real 9-stage phone-control engine + Devanagari redaction + Luhn + tightened `SafetyGuardian` | Step 6 (`ANDROID_USER_REQUEST`) | M1, M2, M3 | PLANNED |
| 36 | AI Brain 2026 free-tier model migration (`gemini-3.5-flash-lite`, `openai/gpt-oss-120b`/`qwen3.8-27b`, `openrouter/free`), per-provider vault, `x-goog-api-key` header | Step 7 (`ANDROID_USER_REQUEST`) | M1, M2 | PLANNED |
| 37 | Standalone mobile/Wi-Fi resilience & privacy (consent toggle for screen upload, scoped cleartext, shared OkHttp, NetworkCallback) | Step 8 (`ANDROID_USER_REQUEST`) | M1, M2, M3, M4 | PLANNED |
| 38 | Performance optimization & honest before/after measurements (APK size, lint, DEX, JVM latencies) | Step 9 (`ANDROID_USER_REQUEST`) | M1, M4, M6 | PLANNED |
| 39 | Premium UI/UX, 10-panel live Status & Metrics Dashboard, Settings draft/key-leak fixes, confirm dialogs, Lint cleanup | Step 10 (`ANDROID_USER_REQUEST`) | M5 | PLANNED |
| 40 | Expanded unit + integration + Tier 1–4 E2E test suite (`LlmClients`, `VoiceEngine`, `SettingsStore`, `SafetyGuardian`, `Annotation`, `Browser`, `Phone`, `Docs`, `Files`, Step 5 commands) | Step 11 | M6 (plus per-milestone unit tests) | PLANNED |
| 41 | All 9 Production Readiness Reports + honest statuses + final APK build & delivery | Steps 12–13 | M6 | PLANNED |

---

## Milestones

| # | Name | Exclusive File Ownership | Dependencies | Status |
|---|------|--------------------------|-------------|--------|
| **M1** | Security, Models/Contracts, Encrypted Settings, DB Safety & Build Hardening | `AndroidManifest.xml`, `res/xml/*`, `core/model/Models.kt`, `core/model/Interfaces.kt`, `core/settings/SettingsStore.kt`, `data/db/AnsuDatabase.kt`, `data/repository/MemoryRepositoryImpl.kt`, `accessibility/SensitiveDataRedactor.kt`, `build.gradle.kts`, `app/build.gradle.kts`, `gradle/libs.versions.toml`, `app/proguard-rules.pro` | none | IN_PROGRESS |
| **M2** | AI Brain, 2026 Provider Migration, Streaming, Fallback, Safety, LocalRouter & ToolRegistry | `agent/llm/LlmClients.kt`, `agent/orchestrator/AgentOrchestrator.kt`, `agent/safety/SafetyGuardian.kt`, `agent/local/LocalCommandRouter.kt`, `agent/tools/ToolRegistry.kt` | M1 | PLANNED |
| **M3** | Voice Control, Accessibility, Phone Execution, Files, Docs, Browser & Studio | `voice/VoiceEngine.kt`, `accessibility/AnsuAccessibilityService.kt`, `phone/PhoneToolsExecutor.kt`, `phone/PermissionChecker.kt`, `files/FileManagerEngine.kt`, `docs/DocumentStudioEngine.kt`, `browser/AgentBrowserEngine.kt`, `studio/CodeStudioEngine.kt` | M1 | PLANNED |
| **M4** | Startup Flow, Screen Capture Optimization, Floating Character & Overlays | `AnsuApp.kt`, `MainActivity.kt`, `di/AppContainer.kt`, `capture/ScreenCaptureService.kt`, `overlay/FloatingAssistantService.kt`, `overlay/FloatingOrbView.kt`, `overlay/AnnotationOverlayManager.kt`, `overlay/OverlayBridge.kt` | M1, M2, M3 | PLANNED |
| **M5** | UI/UX, 10-Panel Dashboard, Tab Keep-Alive, Confirm Dialogs, Branding & Resource/Lint Cleanup | `ui/screens/*.kt`, `ui/components/*.kt`, `ui/theme/*.kt`, `res/values/*.xml`, `res/mipmap-anydpi-v26/*.xml` | M1, M4 | PLANNED |
| **M6** | Final Testing Suite, Release/Debug APK Verification, Benchmarks & 9 Required Reports | `app/src/test/**`, `README.md`, 9 root `*.md` reports (`FULL_APP_AUDIT.md`, `SKYDIVE_FEATURE_COMPARISON.md`, `ROOT_CAUSE_ANALYSIS.md`, `FIX_IMPLEMENTATION_REPORT.md`, `ANDROID_PERMISSIONS_REPORT.md`, `PERFORMANCE_BENCHMARK.md`, `END_TO_END_TEST_REPORT.md`, `SECURITY_AUDIT.md`, `PRODUCTION_READINESS.md`) | M1–M5 | PLANNED |

*Note on execution order*: Running milestones sequentially **M1 → M2 → M3 → M4 → M5 → M6** guarantees zero Gradle daemon lock contention, zero merge conflicts, and immediate compile-time verification of every contract change.

---

## Interface Contracts (Defined in M1, Consumed by M2–M5)

### `core/model/Models.kt`
- `enum class AssistantState`: add `SUCCESS` alongside `IDLE, LISTENING, THINKING, SPEAKING, ACTING, PAUSED, AWAITING_APPROVAL, ERROR`.
- `enum class ListeningMode`: `PUSH_TO_TALK`, `CONTINUOUS_CONVERSATION`, `HANDS_FREE_AFTER_REPLY`.
- `enum class ProviderType`:
  - `GEMINI`: default `"gemini-3.5-flash-lite"`, `supportsVision = true`, `supportsTools = true`, `supportsStreaming = true`, `visionModel = "gemini-3.5-flash-lite"`.
  - `GROQ`: default `"openai/gpt-oss-120b"`, `supportsVision = false` on default text model, `visionModel = "qwen/qwen3.8-27b"`, `supportsTools = true`, `supportsStreaming = true`.
  - `OPENROUTER`: default `"openrouter/free"`, `supportsVision = true`, `visionModel = "nvidia/nemotron-3.5-super-vl:free"`, `supportsTools = true`, `supportsStreaming = true`.
  - `OPENAI_COMPATIBLE`: default `"gpt-4o-mini"`, `supportsVision = true`, `visionModel = "gpt-4o-mini"`, `supportsTools = true`, `supportsStreaming = true`.
  - `OLLAMA`: default `"http://127.0.0.1:11434"`, model `"llama3.2"`, `supportsVision = false`, `supportsTools = true`, `supportsStreaming = true`.
  - `LOCAL_OFFLINE`: no network, `supportsVision = false`, `supportsTools = false`, `supportsStreaming = false`.
- `data class ProviderHealth(provider: ProviderType, status: String, lastLatencyMs: Long?, lastError: String?, rateLimitedUntilMs: Long = 0L, consecutiveFailures: Int = 0)`.
- `data class RuntimeMetricsSnapshot(appStartupMs: Long?, lastVoiceLatencyMs: Long?, lastLlmTtftMs: Long?, lastLlmTotalMs: Long?, lastCaptureMs: Long?, framesCaptured: Long = 0, framesSkippedStatic: Long = 0, lastActionMs: Long?, totalApiRequests: Long = 0, totalApiErrors: Long = 0, totalRateLimits: Long = 0, providerHealth: Map<ProviderType, ProviderHealth> = emptyMap())`.
- `data class StartupStepState(step: Int, title: String, status: String, detail: String, recoverableAction: String? = null)`.
- `data class AiSettings`: preserve existing properties (default-compatible!) + add:
  - `providerApiKeys: Map<ProviderType, String> = emptyMap()` (plus `effectiveApiKey(provider)` helper keeping legacy `apiKey` compatibility)
  - `providerModels: Map<ProviderType, String> = emptyMap()` (plus `effectiveModel(provider)` helper)
  - `providerBaseUrls: Map<ProviderType, String> = emptyMap()`
  - `fallbackEnabled: Boolean = true`
  - `fallbackOrder: List<ProviderType> = listOf(GEMINI, GROQ, OPENROUTER, OLLAMA, LOCAL_OFFLINE)`
  - `allowRemoteScreenUpload: Boolean = false` (explicit consent before sending screen frames to cloud APIs!)
  - `listeningMode: ListeningMode = ListeningMode.PUSH_TO_TALK`
  - `lastTaskCheckpoint: String = ""` (for `"Continue the previous task"`)
  - `activeNetworkMode: String = "AUTO"` (observational metadata)
- `data class TaskProgressItem(step: Int, tool: String, status: String, message: String, timestampMs: Long)`.

### `core/model/Interfaces.kt`
- `FileController`: add `searchDownloads(query: String, maxResults: Int = 20): List<String>` (default implementation returning `emptyList()` for backwards test-double compatibility, real `MediaStore` implementation in `FileManagerEngine`).
- `DocumentController`: add `saveToDownloads(name: String): String?` and `shareDocument(name: String): Boolean` (defaults safe).
- `PhoneExecutor`: keep `openTermuxCommand(command: String): PhoneActionResult` + `switchToNextApp()` helper if helpful.
- `VoiceController` (or `VoiceEngine` methods): add `setListeningMode(mode: ListeningMode)`.
- `Orchestrator` control: `pauseTask()`, `resumeTask()`, `cancelCurrentTask()`, `resumeLastTask()`, `injectCorrection(text: String)`.
- `LlmClient`: keep `complete(...)` signature compatible, adding optional `onStreamDelta` or streaming internally via `onToken` callback!

---

## Code Layout

Preserves existing package conventions under `app/src/main/java/com/ansu/ai/` and `app/src/test/java/com/ansu/ai/`:
- New files allowed only where cohesive:
  - `app/src/main/res/xml/network_security_config.xml`
  - `app/src/main/java/com/ansu/ai/core/metrics/RuntimeMetrics.kt` (optional lightweight thread-safe tracker)
  - `app/schemas/` (Room exported schema JSONs)
  - New JVM unit/E2E test files under `app/src/test/java/com/ansu/ai/`
  - 9 root-level Markdown reports specified in Step 12
- Never place source code, tests, or deliverables inside `.agents/teamwork/`.
- Do NOT commit `.agents/teamwork/` to git.
