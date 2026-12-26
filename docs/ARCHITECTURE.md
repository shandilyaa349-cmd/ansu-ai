# Ansu AI Architecture

This document describes the runtime architecture, package layout, orchestration loop, safety policy matrix, and optional external relay integration for **Ansu AI** (`com.ansu.ai`). For a feature-by-feature comparison against OpenAI Skydive, see [FEATURE_AUDIT.md](FEATURE_AUDIT.md).

---

## High-Level Architecture

```mermaid
flowchart TB
    subgraph UI["Voice, UI & Overlay Surfaces"]
        MainUI["MainActivity / Compose UI (6 tabs + AssistantOrb)"]
        Voice["VoiceEngine (EN/HI/Hinglish STT/TTS, Barge-In, Paused Guard)"]
        Overlay["FloatingAssistantService (Edge-Dock Min, Companion, Annotations)"]
    end

    Orch["AgentOrchestrator (Observe-Plan-Execute-Verify, Pause, Takeover, Correction)"]
    Router["LocalCommandRouter (EN/HI/Hinglish offline & workflow chains)"]
    LLM["MultiProviderLlmClient (GeminiClient / OpenAiCompatClient)"]
    Safety["SafetyGuardian (Risk Policy & Approval Gate)"]
    Registry["ToolRegistry (67 Typed JSON-Schema Tools)"]

    subgraph Controllers["Platform & Feature Controllers"]
        Screen["ScreenController (AnsuAccessibilityService + Redactor + Takeover)"]
        Capture["ScreenCaptureProvider (ScreenCaptureService MediaProjection, in-memory)"]
        Phone["PhoneExecutor (PhoneToolsExecutor + Hindi aliases)"]
        Browser["BrowserController (AgentBrowserEngine + DuckDuckGo Research)"]
        Studio["CodeStudioController (CodeStudioEngine + ConsoleJsBridge + Templates)"]
        Docs["DocumentController (DocumentStudioEngine + OoxmlBuilder + PdfDocument)"]
        Files["FileManagerController (FileManagerEngine + FileManagerPathGuard)"]
        Memory["MemoryRepository (MemoryRepositoryImpl + AnsuDatabase + MemoryExtractor)"]
        OverlayCtrl["OverlayController (OverlayBridge + Virtual Cursor & Style)"]
    end

    MainUI <--> Orch
    Voice <--> Orch
    Overlay <--> OverlayCtrl
    OverlayCtrl <--> Orch

    Orch <--> Router
    Orch <--> LLM
    Orch <--> Safety
    Orch <--> Memory
    Orch --> Screen
    Orch --> Capture
    Safety --> Registry

    Registry --> Screen
    Registry --> Capture
    Registry --> Phone
    Registry --> Browser
    Registry --> Studio
    Registry --> Docs
    Registry --> Files
    Registry --> Memory
    Registry --> OverlayCtrl
```

---

## Module & Package Breakdown

All source code lives under `app/src/main/java/com/ansu/ai/`.

| Package | Key Classes / Objects | Responsibility |
| --- | --- | --- |
| `com.ansu.ai` | `AnsuApp`, `MainActivity` | Application entry point initializing `SettingsStore`, plus edge-to-edge dark `ComponentActivity` hosting 6 tabs, runtime permission launchers (`RECORD_AUDIO`, `POST_NOTIFICATIONS`), `MediaProjectionManager.createScreenCaptureIntent()` launcher, `ON_RESUME` refresh, and overlay-safe `onDestroy` lifecycle. |
| `di` | `AppContainer` | Composition root wiring all engines/repositories (`DocumentStudioEngine`, `FileManagerEngine`, `webResearcher`, `ScreenCaptureService.holder`), syncing `settingsStore` (`language`, `manualTakeoverAutoPause`, `actionSpeed`, `screenWatchIntervalMs`, annotation colors), wiring **Manual Takeover** callbacks (`isAgentActingProvider`, `onManualTakeoverDetected`, `onTakeOverRequested`), handling `ToolRegistry` events, mirroring `orchestrator.isPaused` ↔ `OverlayBridge`/`VoiceEngine`, routing mid-task text submissions to `injectCorrection`, and exposing `startScreenCapture()`, `stopScreenCapture()`, `openAssistant()`, and `setOverlayMinimized()`. |
| `ui.theme` / `ui.components` / `ui.screens` | `AnsuTheme`, `AssistantOrb`, `AnsuComponents`, `AssistantScreen`, `BrowserScreen`, `StudioScreen`, `MemoryScreen`, `SetupScreen`, `SettingsScreen` | Obsidian/Cyan/Violet Material 3 UI, expressive 60fps blinking AI companion `AssistantOrb`, language badge, **Open Assistant** & `MINIMIZE/EXPAND` chips, Pause/Resume/**Take Over**/Stop bar, `Create Document`/`Research Web` quick chips, live `WebView` browser with **Research** tab, Code Studio + `WorkspaceFilesDialog` + `DocumentsDialog` (`.docx`/`.pdf`/`.xlsx`/`.csv`/`.pptx`/`.md`), Memory/Audit/Macros manager, Setup readiness cards (incl. **Start Live Vision**), and Settings (Language, Manual Takeover, Action Speed, Continuous Screen Watch, Annotation Appearance). |
| `core.model` | `Models.kt`, `Interfaces.kt` | Shared `@Serializable` models/enums (`AssistantLanguage`, `AssistantState` incl. `PAUSED`, `RiskLevel`, `AutonomyMode`, `ProviderType`, `AiSettings` incl. `language`/`manualTakeoverAutoPause`/`actionSpeed`/`continuousScreenWatch`/`screenWatchIntervalMs`/annotation colors, `AnnotationKind` incl. `CURSOR`, `AgentRole` incl. `FILES`/`DOCS`, `WorkspaceFileInfo`, `CreatedDocumentInfo`, `ResearchResult`, `PermissionStatus` incl. `mediaProjectionActive`, `AgentEvent` incl. `AnnotationStyleChanged`) plus controller interfaces (`ScreenCaptureProvider`, `FileManagerController`, `DocumentController`, `AgentOrchestratorApi`, default no-op `VoiceController.setLanguage` & `OverlayController.setMinimized`). |
| `core.settings` | `SettingsStore` | `SharedPreferences`-backed `SettingsRepository` using `ansu_settings` (excluded from cloud backup and device transfer). Persists `language` (default `AUTO_HINGLISH`), `manualTakeoverAutoPause` (default `true`), `actionSpeed` (`0.5f..2.0f`), `screenWatchIntervalMs` (`500L..5000L`), and annotation colors; defaults to `GEMINI` if an API key is stored, otherwise `LOCAL_OFFLINE`. |
| `data.db` | `AnsuDatabase`, `ChatMessageEntity`/`Dao`, `MemoryItemEntity`/`Dao`, `AuditLogEntity`/`Dao`, `WorkflowMacroEntity`/`Dao` | Room `2.6.1` database (`ansu_ai.db`, version `1`, `exportSchema = false`, native SQLite types only with JSON-encoded tag lists). |
| `data.memory` | `MemoryExtractor` | Pure-Kotlin Unicode-safe extractor (`[^\p{L}\p{M}\p{N}]+` preserving Devanagari matras/danda) with English, Hindi, and Hinglish rules (`yaad rakho`, `mera naam`, `mujhe ... pasand`, `main ... mein rehta`), interrogative guards, offline relevance scorer (`scoreRelevance`, `rankRelevant`), and prompt formatter. |
| `data.repository` | `MemoryRepositoryImpl` | Implements `MemoryRepository` across chat messages, memories, audit logs, and workflow macros, reversing `getRecentMessages` chronologically and invoking `MemoryExtractor.rankRelevant` for memory recall. |
| `capture` | `ScreenCaptureService`, `ScreenCaptureHolder` | Android 14+ safe foreground service (`foregroundServiceType="mediaProjection"`, calling `startForeground` before `getMediaProjection` and registering `MediaProjection.Callback` before `createVirtualDisplay`). Streams `VirtualDisplay` + `ImageReader` frames throttled by `intervalMs`, scales ≤720px JPEG quality 60, encodes `Base64.NO_WRAP` **strictly in memory** (never written to disk). |
| `accessibility` | `AnsuAccessibilityService`, `ScreenControllerHolder`, `SensitiveDataRedactor` | BFS UI tree capture (max 150 meaningful nodes, API <33 recycling), `labeledBy`/`hintText` context redaction, `actionSpeed`-scaled gesture durations (`(baseMs / actionSpeed).coerceIn(80, 1800)`), live `MediaProjection` frame reuse (`<5s` old) with `@RequiresApi(Build.VERSION_CODES.R) captureScreenshotApi30()` fallback, **Manual Takeover detection** (`TYPE_VIEW_CLICKED`/`TYPE_VIEW_SCROLLED` outside Ansu's package `>1100ms` after last self-action), clickable-parent tap walk, `ACTION_SET_TEXT` + clipboard paste fallback, and global actions. |
| `phone` | `PhoneToolsExecutor`, `PermissionChecker` | Implements 15 `PhoneExecutor` actions (including Devanagari/Hindi app aliases such as `यूट्यूब`, `व्हाट्सऐप`, `क्रोम`, `सेटिंग्स`, `कैमरा`, `मैप्स`, safe `ACTION_DIAL`/gated `ACTION_CALL`, SMS, email, clipboard, flashlight, volume, battery/device info, alarms/timers, sharing, Termux command intent) and reports `PermissionStatus` incl. `mediaProjectionActive` and `screenCaptureReady`. |
| `voice` | `VoiceEngine` | Main-dispatcher `SpeechRecognizer` supporting `AUTO_HINGLISH` (`en-IN` + `hi-IN` + `en-US` additional languages), `ENGLISH_IN`, `HINDI_IN`, `ENGLISH_US`, one-shot fallback on `ERROR_LANGUAGE_NOT_SUPPORTED`/`UNAVAILABLE`, barge-in, auto-listen backoff with `setPaused` guard, and sentence-chunked `TextToSpeech` with per-chunk Devanagari (`\u0900..\u097F`) locale detection (`hi-IN` vs. `en-IN` → `Locale.US`). |
| `overlay` | `FloatingAssistantService`, `FloatingOrbView`, `AnnotationOverlayManager`, `OverlayBridge` | Foreground service (`specialUse|microphone` on API 34+ with `SecurityException` fallback), expressive animated AI companion pod (`70dp`, blinking state-reactive eyes across all 8 states), **double-tap minimizes to a `16dp × 60dp` edge-docked glowing handle pill** (tap expands), `Min` / `Take Over` / `Pause`/`Resume` / `Stop` controls, live state indicator pills, non-touchable animated annotations (`CIRCLE`, `RECT`, `ARROW`, `LABEL`, `RIPPLE`, **`CURSOR`**) with customizable colors, floating approval card, and `StateFlow`/`SharedFlow` bridge. |
| `browser` | `AgentBrowserEngine` | Attachable `WebView` with URL normalization, DuckDuckGo search fallback, DOM indexing (`data-ansu-idx`), visible text extraction, click/fill/scroll/JS evaluation, screenshot capture, console log ring buffer (100 entries), OkHttp headless `fetchPageText` fallback, and **`researchWeb(query, maxResults)`** (`parseDuckDuckGoResults` decoding `uddg=` redirects & HTML entities). |
| `studio` | `CodeStudioEngine`, `CodeTemplates`, `HtmlPreviewBundler` | Project storage in `filesDir/ansu_studio/<projectId>/project.json`, 6 offline starter templates (`web_app`, `todo_app`, `calculator`, `canvas_game`, `python_cli`, `android_compose`), HTML/CSS/JS inline preview bundler with concrete `inner class ConsoleJsBridge` (`@JavascriptInterface postMessage`), ZIP export via `FileProvider`, and Termux run intent helper. |
| `docs` | `OoxmlBuilder`, `DocumentStudioEngine` | Pure-Kotlin OOXML ZIP builder (`buildDocx`, `buildXlsx`, `buildPptx`, `buildCsv`, `buildHtmlDocument`, `buildMarkdown`, full UTF-8/Devanagari XML escaping) and Android `DocumentStudioEngine` (`filesDir/ansu_workspace/documents/`, reusing `FileManagerPathGuard`, native multi-page A4 `PdfDocument` generation, `MediaStore` export to `Downloads/AnsuAI`, and `FileProvider` sharing). |
| `files` | `FileManagerEngine`, `FileManagerPathGuard` | Sandboxed workspace rooted at `filesDir/ansu_workspace/` (seeds `welcome.txt`). `FileManagerPathGuard` rejects null bytes, leading slashes, Windows drive prefixes, `..` traversal, sibling-prefix tricks, and symlink escapes. Supports `listFiles`, `readFile` (25k char cap), `writeFile`, `deleteFile`, `createDirectory`, `searchFiles`, `MediaStore` export to `Downloads/AnsuAI`, and `FileProvider` sharing. |
| `agent.llm` | `GeminiClient`, `OpenAiCompatClient`, `MultiProviderLlmClient`, `LlmProviderException`, `createDefaultLlmOkHttpClient` | Pure `kotlinx.serialization` REST clients for Gemini (`generateContent`) and OpenAI-compatible endpoints (Groq, OpenRouter with `HTTP-Referer`/`X-Title`, Ollama, custom). Omits body/header logging and scrubs keys/`Bearer` tokens from errors. |
| `agent.local` | `LocalCommandRouter` | Zero-key regex/intent router supporting **English, Hindi (Devanagari), and Hinglish** across apps, screen, phone, browser/web research, Office documents, Code Studio (with template alias normalization), sandboxed files, memory, annotation colors/speed, minimize/expand/pause/resume, and **multi-app workflow chaining**. |
| `agent.safety` | `SafetyGuardian`, `SafetyDecision` | Policy evaluator and coroutine-suspending approval coordinator (`CompletableDeferred`) shared between in-app UI and floating overlay approval cards. |
| `agent.tools` | `ToolRegistry` | Registers and executes **67** typed JSON-Schema tools. Emits `AnnotationKind.CURSOR` + `RIPPLE` before pointer screen actions, prefers fresh `ScreenCaptureProvider` frames on `read_screen`, delegates `web_research`, `doc_*`, and `minimize_assistant`. |
| `agent.orchestrator` | `AgentOrchestrator` | Central coordinator implementing `AgentOrchestratorApi` for barge-in cancellation, Pause/Resume gating, **`manualTakeover()`**, live `injectCorrection` steering, continuous live screen watch, stuck-loop recovery, Observe → Plan → Execute → Verify steps, persistence, memory recall, auto-memory, offline vs. LLM loop, safety gating, audit logging, overlay state updates, and TTS. |

### Tool Registry Breakdown (67 Tools)

| `AgentRole` | Count | Tools |
| --- | --- | --- |
| `SCREEN` | 13 | `read_screen`, `tap`, `long_press`, `swipe`, `scroll_screen`, `click_text`, `click_node`, `type_text`, `press_back`, `press_home`, `open_recents`, `open_notifications`, `lock_screen` |
| `ORCHESTRATOR` (overlay & tuning) | 6 | `annotate_screen` (incl. `CURSOR`), `clear_annotations`, `toggle_floating_orb`, `configure_annotations`, `set_action_speed`, `minimize_assistant` |
| `PHONE` | 16 | `open_app`, `list_apps`, `set_alarm`, `set_timer`, `set_flashlight`, `get_battery`, `get_device_info`, `place_call`, `compose_sms`, `compose_email`, `get_clipboard`, `set_clipboard`, `adjust_volume`, `open_url`, `open_system_setting`, `share_text` |
| `BROWSER` | 8 | `browser_navigate`, `browser_search`, `browser_read_page`, `browser_click`, `browser_type`, `browser_scroll`, `browser_back`, `web_research` |
| `CODER` | 7 | `studio_list_projects`, `studio_create_project`, `studio_write_file`, `studio_read_file`, `studio_delete_file`, `studio_open_preview`, `studio_export_zip` |
| `FILES` | 6 | `file_list`, `file_read`, `file_write`, `file_delete`, `file_mkdir`, `file_search` |
| `DOCS` | 5 | `doc_create_document`, `doc_create_spreadsheet`, `doc_create_presentation`, `doc_list`, `doc_delete` |
| `MEMORY` | 6 | `memory_save`, `memory_search`, `memory_list`, `memory_delete`, `macro_save`, `macro_list` |

---

## Agent Orchestration Loop

Every user message or voice command enters `AgentOrchestrator.submitUserMessage()` / `submitCommand()`:

1. **Request-ID Cancellation & Barge-In:**
   - Immediately stops active TTS (`voiceController?.stopSpeaking()`).
   - Generates a new `req_<12-hex>` ID and stores it in `activeRequestId: AtomicReference<String?>`.
   - Denies/clears any waiting approvals (`safetyGuardian.cancelAllPending()`), hides any floating approval card, and cancels the previous `activeJob`.
   - Every async checkpoint verifies `isActive(requestId)` so stale runs cannot mutate UI state, emit tokens, or execute tools after a barge-in.
2. **Pause / Resume, Manual Takeover & Mid-Task Correction (`injectCorrection`):**
   - `pauseTask()` sets `isPaused = true`, transitions state to `AssistantState.PAUSED`, and stops TTS/listening safely. `awaitIfPaused(requestId)` gates every LLM call and every tool execution in both offline and LLM flows.
   - `manualTakeover(reason)` pauses cleanly without losing task state when a user touches/scrolls the screen during `ACTING` (detected by `AnsuAccessibilityService`) or taps **Take Over**.
   - `resumeTask()` clears `isPaused` and resumes execution from the exact paused step.
   - `injectCorrection(feedback)` stops active TTS, enqueues steering text into a `ConcurrentLinkedQueue<String>`, and auto-resumes if paused. Before each LLM turn, queued entries are drained and appended as high-priority `USER LIVE CORRECTION: ...` messages so the agent redirects live without losing progress.
3. **Durable Persistence & Auto-Memory:**
   - Persists the user `ChatMessage` in Room (`chat_messages`).
   - If `settings.autoMemory` is enabled and `autoMemoryExtractor` is wired, runs zero-key English/Hindi/Hinglish preference/fact extraction (persisted once by `MemoryRepositoryImpl.extractAndSaveMemories`).
4. **Observe — Memory Recall & Screen Context:**
   - Emits an `Observe` step, calls `memoryRepository.searchMemories(userText, limit = 6)` (Unicode-safe lexical/recency scoring), and loads up to 16 recent chat messages chronologically.
   - When `attachScreen` is true (or `shouldAutoAttachScreen(text)` matches) and the provider is not `LOCAL_OFFLINE`, captures a redacted `ScreenSnapshot` preferring fresh live `ScreenCaptureProvider` frames (`<5s` old) before falling back to `@RequiresApi(Build.VERSION_CODES.R) captureScreenshotApi30()`.
5. **Plan → Execute → Verify (Offline vs. Multi-Step LLM Loop):**
   - **Offline Path:** Used when `provider == ProviderType.LOCAL_OFFLINE` or when `provider.requiresApiKey && apiKey.isBlank()`. `LocalCommandRouter` maps English/Hindi/Hinglish commands (including multi-app workflow chains) to direct answers and/or typed tool calls, emitting `Plan`, executing through `awaitIfPaused` + `executeWithSafety(...)`, and emitting `Verify`.
   - **LLM Path:** Builds a system prompt combining `systemPersona`, **`settings.language` guidance** (`AUTO_HINGLISH` / `HINDI_IN` / `ENGLISH_IN` / `ENGLISH_US`), specialist roles (incl. `DOCS`, `web_research`, `minimize_assistant`), **Observe → Plan → Execute → Verify** instructions, active `AutonomyMode`, recalled memories, and redacted screen summary. Iterates up to `maxSteps` (default `12`, clamped to `1..25` in the orchestrator loop; `SettingsStore` clamps saved values to `1..30`):
     - Drains `correctionQueue` and calls `MultiProviderLlmClient.complete(...)` with all 67 tool definitions. Transient retryable errors (`429` or `5xx`) trigger one retry after `1500ms`.
     - Deduplicates `AssistantToken` emissions when streamed via callback vs. returned whole.
     - Executes each returned `ToolCallRequest` sequentially through `awaitIfPaused` → `SafetyGuardian` → `ToolRegistry` (emitting `CURSOR` + `RIPPLE` virtual pointer before screen clicks/gestures) → `AuditLog`.
     - **Continuous Live Screen Watch:** After any screen/phone/browser mutating tool, delays `(450L / actionSpeed).coerceIn(150L, 1200L)` and (when `settings.continuousScreenWatch` is enabled) captures a fresh snapshot/live frame and appends a `LIVE SCREEN UPDATE` observation for the next LLM turn.
     - **Stuck-Loop Detector & Recovery:** Tracks repeated `(toolName, argsJson)` failures or unchanged `screenHash` values across mutating actions; injects a `RECOVERY HINT` at count **2**, and cleanly stops with an explanation at count **3**.
     - Refreshes `activePackage` whenever `read_screen` succeeds so subsequent risk checks inspect the current foreground app.
6. **Completion, Audit & Speech:**
   - Persists the assistant reply in Room, emits `AgentEvent.Completed`, and optionally speaks a markdown-stripped summary (`take(360)`) via `VoiceEngine` (auto-switching TTS to `hi-IN` for Devanagari chunks).
   - Every tool decision (`AUTO_ALLOWED`, `APPROVED`, `DENIED`, `BLOCKED`) and outcome is saved in `audit_logs`.

---

## Safety Guardian Risk Matrix

`SafetyGuardian.evaluate()` classifies every tool call into an effective `RiskLevel` and applies the configured `AutonomyMode`.

| Effective `RiskLevel` | Examples & Dynamic Escalation Rules | `ASK_ALWAYS` | `BALANCED` *(default)* | `AUTONOMOUS_SAFE` |
| --- | --- | --- | --- | --- |
| **`BLOCKED`** | `factory_reset`, `wipe_device`, `confirm_payment`; destructive patterns (`rm -rf`, `mkfs`, `dd if=`, `factory reset`, `erase all data`, `wipe data`, `reboot bootloader`, fork bombs, `chmod -R 777 /`); **file/doc path traversal or system paths** (`../`, `..\\`, `/system`, `/data/data`, `/proc`, `/dev` on `FILE_TOOLS` incl. `doc_delete` & `studio_delete_file`); typing passwords, CVVs, PINs, OTPs, secret keys, or 13–19 digit card numbers; payment confirmations / UPI PIN entry in **English, Hindi, and Hinglish** (`paise bhejo`, `paisa bhejo`, `paise transfer`, `paise do`, `bhugtan`, `upi pin`, `card number`, `पैसा`, `पैसे`, `भुगतान`, `पासवर्ड`, `ओटीपी`); uninstalling/disabling security apps (Play Protect, antivirus, device admin, Find My Device). | **Refuse (always)** | **Refuse (always)** | **Refuse (always)** |
| **`HIGH`** | **`file_delete`**, **`doc_delete`**, **`studio_delete_file`**, direct `place_call` (`direct=true`), `compose_sms`, `compose_email`, `run_termux_command`, `shell_exec`; UI/browser commit actions matching high-stakes English/Hindi/Hinglish verbs (`send message`, `send email`, `send sms`, `submit`, `confirm order`, `confirm purchase`, `buy now`, `place order`, `checkout`, `pay now`, `transfer funds`, `wire transfer`, `delete account`, `uninstall`, `remove permanently`, `publish`, `post publicly`, `hatao`, `mita do`, `delete karo`, `हटाओ`, `मिटाओ`); typing or clicking inside financial/payment apps (`gpay`, `phonepe`, `paytm`, `bhim`, `upi`, `bank`, `wallet`, `paypal`, `venmo`, `stripe`, `cashapp`, `binance`, `coinbase`, `zerodha`, `groww`, `cred`). | **Ask approval** | **Ask approval** | **Ask approval** |
| **`MEDIUM`** | Workspace & document mutations (`file_write`, `file_mkdir`, `doc_create_document`, `doc_create_spreadsheet`, `doc_create_presentation`); sensitive/external actions (`open_url`, `share_text`, `set_clipboard`, `open_system_setting`, dialer `place_call`); third-party UI mutations; benign device controls (`open_app`, `adjust_volume`, `set_flashlight`, `set_alarm`, `set_timer`). | **Ask approval** | **Ask** if sensitive/external tool, deletion, or UI mutation outside `com.ansu.ai`; **Allow** benign controls | **Allow** (`file_delete`, `doc_delete`, and `studio_delete_file` are escalated to `HIGH` and always ask) |
| **`LOW`** | Pure read-only tools (`read_screen`, `get_battery`, `get_device_info`, `list_apps`, `get_clipboard`, `memory_search`, `memory_list`, `macro_list`, `browser_read_page`, **`web_research`**, `studio_list_projects`, `studio_read_file`, `file_list`, `file_read`, `file_search`, **`doc_list`**) and benign local mutations (e.g., annotations, `configure_annotations`, `set_action_speed`, `minimize_assistant`, saving memory/studio files). | **Allow** pure read-only; **Ask** mutating tools | **Auto-allow** | **Auto-allow** |

> All approvals suspend on a `CompletableDeferred<Boolean>` inside `SafetyGuardian.requestApproval()`, allowing either the in-app Compose UI or the floating `FloatingAssistantService` approval card to resolve the exact same request. Barge-in or cancellation immediately resolves pending approvals as `false` (denied).

---

## Optional: Attaching an External OpenAI-Compatible Relay

Ansu AI is completely standalone and does **not** require any backend server. However, if you later want to route inference through a self-hosted gateway, LAN server, or an external remote/`eve`-compatible agent relay exposing an OpenAI-compatible Chat Completions API:

1. Expose a `POST /v1/chat/completions` (or `/chat/completions`) endpoint supporting standard `messages`, `tools` / `tool_calls`, `tool` role responses, and optional `image_url` data URIs.
2. In **Settings**, choose **`OpenAI-Compatible`** (`ProviderType.OPENAI_COMPATIBLE`):
   - **Base URL:** Set your relay base URL (e.g., `https://your-relay.example/v1` or a LAN HTTP address such as `http://<host>:<port>/v1` — `usesCleartextTraffic="true"` is already enabled for local/LAN relays). `OpenAiCompatClient` appends `/v1/chat/completions` or `/chat/completions` automatically if not already present.
   - **API Key:** Provide the relay's bearer token (stored locally in `ansu_settings.xml`, excluded from backups, and never logged).
   - **Model:** Set the model/agent alias expected by your relay.
3. Tap **Test Connection** to verify reachability.

Because the relay plugs in behind `LlmProviderClient`, Ansu AI continues to run `SafetyGuardian`, `SensitiveDataRedactor`, Room persistence, local tools, voice barge-in, and floating overlays entirely on-device.
