# Ansu AI Architecture

This document describes the runtime architecture, package layout, orchestration loop, safety policy matrix, and optional external relay integration for **Ansu AI** (`com.ansu.ai`).

---

## High-Level Architecture

```mermaid
flowchart TB
    subgraph UI["Voice, UI & Overlay Surfaces"]
        MainUI["MainActivity / Compose UI (6 tabs)"]
        Voice["VoiceEngine (STT / TTS / Barge-In)"]
        Overlay["FloatingAssistantService + FloatingOrbView + AnnotationOverlayManager"]
    end

    Orch["AgentOrchestrator (Request-ID cancellation & loop)"]
    Router["LocalCommandRouter (Zero-key offline routing)"]
    LLM["MultiProviderLlmClient (GeminiClient / OpenAiCompatClient)"]
    Safety["SafetyGuardian (Risk Policy & Approval Gate)"]
    Registry["ToolRegistry (52 Typed JSON-Schema Tools)"]

    subgraph Controllers["Platform & Feature Controllers"]
        Screen["ScreenController (AnsuAccessibilityService + SensitiveDataRedactor)"]
        Phone["PhoneExecutor (PhoneToolsExecutor)"]
        Browser["BrowserController (AgentBrowserEngine)"]
        Studio["CodeStudioController (CodeStudioEngine + HtmlPreviewBundler + CodeTemplates)"]
        Memory["MemoryRepository (MemoryRepositoryImpl + AnsuDatabase + MemoryExtractor)"]
        OverlayCtrl["OverlayController (OverlayBridge)"]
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
    Safety --> Registry

    Registry --> Screen
    Registry --> Phone
    Registry --> Browser
    Registry --> Studio
    Registry --> Memory
    Registry --> OverlayCtrl
```

---

## Module & Package Breakdown

All source code lives under `app/src/main/java/com/ansu/ai/`.

| Package | Key Classes / Objects | Responsibility |
| --- | --- | --- |
| `com.ansu.ai` | `AnsuApp` | Application entry point; initializes `SettingsStore`, exposes `instance`, `isInitialized`, and `@Volatile var appContainer: Any?`. |
| `core.model` | `Models.kt`, `Interfaces.kt` | Shared `@Serializable` data models and enums (`AssistantState`, `RiskLevel`, `AutonomyMode`, `ProviderType`, `AiSettings`, `UiNodeInfo`, `ScreenSnapshot`, `OverlayAnnotation`, `AgentRole`, `ToolDefinition`, `ToolCallRequest`, `ToolExecutionResult`, `ApprovalRequest`, `AgentStep`, `ChatMessage`, `MemoryItem`, `AuditLogEntry`, `WorkflowMacro`, `CodeProject`, `CodeFile`, `BrowserState`, `PermissionStatus`, `MainTab`, `AgentEvent`) plus controller/repository interfaces. |
| `core.settings` | `SettingsStore` | `SharedPreferences`-backed `SettingsRepository` using `ansu_settings` (excluded from cloud backup and device transfer). Defaults to `GEMINI` if an API key is stored, otherwise `LOCAL_OFFLINE`. |
| `data.db` | `AnsuDatabase`, `ChatMessageEntity`/`Dao`, `MemoryItemEntity`/`Dao`, `AuditLogEntity`/`Dao`, `WorkflowMacroEntity`/`Dao` | Room `2.6.1` database (`ansu_ai.db`, version `1`, `exportSchema = false`, native SQLite types only with JSON-encoded tag lists). |
| `data.memory` | `MemoryExtractor` | Pure-Kotlin heuristic extractor (`extract`), offline relevance scorer (`scoreRelevance`, `hasLexicalMatch`, `rankRelevant`) with pinned/recency boosts, and prompt formatter (`formatForPrompt`). |
| `data.repository` | `MemoryRepositoryImpl` | Implements `MemoryRepository` across chat messages, memories, audit logs, and workflow macros, reversing `getRecentMessages` chronologically and invoking `MemoryExtractor.rankRelevant` for memory recall. |
| `accessibility` | `AnsuAccessibilityService`, `ScreenControllerHolder`, `SensitiveDataRedactor` | BFS UI tree capture (max 150 meaningful nodes, API <33 recycling), `labeledBy`/`hintText` context redaction, API 30+ `takeScreenshot()` (scaled ≤720px, JPEG 65, base64 `NO_WRAP`), gesture strokes, node/text tap with clickable-parent walk, `ACTION_SET_TEXT` + clipboard paste fallback, and global actions. |
| `phone` | `PhoneToolsExecutor`, `PermissionChecker` | Implements 15 `PhoneExecutor` actions (alias/fuzzy app lookup, URLs, settings, safe `ACTION_DIAL` / gated `ACTION_CALL`, SMS, email, clipboard, flashlight, volume, battery/device info, alarms/timers, sharing, Termux command intent) and checks runtime/special permissions. |
| `voice` | `VoiceEngine` | Main-dispatcher `SpeechRecognizer` (`PARTIAL_RESULTS`, smoothed RMS dB `0f..1f`, barge-in, auto-listen backoff) and sentence-chunked `TextToSpeech` with pre-init queue and synthetic speech amplitude pulse. |
| `overlay` | `FloatingAssistantService`, `FloatingOrbView`, `AnnotationOverlayManager`, `OverlayBridge` | Foreground service (`specialUse|microphone` on API 34+ with `SecurityException` fallback), draggable reactive canvas orb, non-touchable animated annotation window (`CIRCLE`, `RECT`, `ARROW`, `LABEL`, `RIPPLE`), floating command bar, approval card, and `StateFlow`/`SharedFlow` bridge. |
| `browser` | `AgentBrowserEngine` | Attachable `WebView` with URL normalization, DuckDuckGo search fallback, DOM indexing (`data-ansu-idx`), visible text extraction, click/fill/scroll/JS evaluation, screenshot capture, console log ring buffer (100 entries), and OkHttp headless `fetchPageText` fallback. |
| `studio` | `CodeStudioEngine`, `CodeTemplates`, `HtmlPreviewBundler` | Project storage in `filesDir/ansu_studio/<projectId>/project.json`, 6 offline starter templates (`web_app`, `todo_app`, `calculator`, `canvas_game`, `python_cli`, `android_compose`), HTML/CSS/JS inline preview bundler with `window.__ansuConsoleBridge` (and code overview rendering for Python/Compose), ZIP export via `FileProvider`, and Termux run intent helper. |
| `agent.llm` | `GeminiClient`, `OpenAiCompatClient`, `MultiProviderLlmClient`, `LlmProviderException`, `createDefaultLlmOkHttpClient` | Pure `kotlinx.serialization` REST clients for Gemini (`generateContent`) and OpenAI-compatible endpoints (Groq, OpenRouter with `HTTP-Referer`/`X-Title`, Ollama, custom). Omits body/header logging and scrubs keys/`Bearer` tokens from errors. |
| `agent.local` | `LocalCommandRouter` | Zero-key regex/intent router mapping natural-language mobile commands directly to typed `ToolCallRequest`s, spoken replies, direct answers, and suggested tab switches. |
| `agent.safety` | `SafetyGuardian`, `SafetyDecision` | Policy evaluator and coroutine-suspending approval coordinator (`CompletableDeferred`) shared between in-app UI and floating overlay approval cards. |
| `agent.tools` | `ToolRegistry` | Registers and executes **52** typed tools with JSON Schemas, wrapping execution failures into `ToolExecutionResult(success = false, ...)` while rethrowing `CancellationException`. |
| `agent.orchestrator` | `AgentOrchestrator` | Central coordinator implementing `AgentOrchestratorApi` for barge-in cancellation, persistence, memory recall, auto-memory, offline vs. LLM loop, safety gating, audit logging, overlay state updates, and TTS. |

### Tool Registry Breakdown (52 Tools)

| `AgentRole` | Count | Tools |
| --- | --- | --- |
| `SCREEN` | 13 | `read_screen`, `tap`, `long_press`, `swipe`, `scroll_screen`, `click_text`, `click_node`, `type_text`, `press_back`, `press_home`, `open_recents`, `open_notifications`, `lock_screen` |
| `ORCHESTRATOR` (overlay) | 3 | `annotate_screen`, `clear_annotations`, `toggle_floating_orb` |
| `PHONE` | 16 | `open_app`, `list_apps`, `set_alarm`, `set_timer`, `set_flashlight`, `get_battery`, `get_device_info`, `place_call`, `compose_sms`, `compose_email`, `get_clipboard`, `set_clipboard`, `adjust_volume`, `open_url`, `open_system_setting`, `share_text` |
| `BROWSER` | 7 | `browser_navigate`, `browser_search`, `browser_read_page`, `browser_click`, `browser_type`, `browser_scroll`, `browser_back` |
| `CODER` | 7 | `studio_list_projects`, `studio_create_project`, `studio_write_file`, `studio_read_file`, `studio_delete_file`, `studio_open_preview`, `studio_export_zip` |
| `MEMORY` | 6 | `memory_save`, `memory_search`, `memory_list`, `memory_delete`, `macro_save`, `macro_list` |

---

## Agent Orchestration Loop

Every user message or voice command enters `AgentOrchestrator.submitUserMessage()` / `submitCommand()`:

1. **Request-ID Cancellation & Barge-In:**
   - Immediately stops active TTS (`voiceController?.stopSpeaking()`).
   - Generates a new `req_<12-hex>` ID and stores it in `activeRequestId: AtomicReference<String?>`.
   - Denies/clears any waiting approvals (`safetyGuardian.cancelAllPending()`), hides any floating approval card, and cancels the previous `activeJob`.
   - Every async checkpoint verifies `isActive(requestId)` so stale runs cannot mutate UI state, emit tokens, or execute tools after a barge-in.
2. **Durable Persistence & Auto-Memory:**
   - Persists the user `ChatMessage` in Room (`chat_messages`).
   - If `settings.autoMemory` is enabled and `autoMemoryExtractor` is wired, extracts structured preference/fact memories with zero API calls and saves them to `memories`.
3. **Memory Recall & Screen Context:**
   - Calls `memoryRepository.searchMemories(userText, limit = 6)` (scored offline by `MemoryExtractor.rankRelevant`).
   - Loads up to 16 recent chat messages from `sessionId` in chronological order.
   - If `attachScreen` is true (or `shouldAutoAttachScreen(text)` detects phrases like `"on my screen"`, `"look at"`, `"screenshot"`) and the provider is not `LOCAL_OFFLINE`, captures a redacted `ScreenSnapshot` including a compressed JPEG screenshot; otherwise reuses the cached snapshot.
4. **Routing — Offline vs. Multi-Step LLM Loop:**
   - **Offline Path:** Used when `provider == ProviderType.LOCAL_OFFLINE` or when `provider.requiresApiKey && apiKey.isBlank()`. `LocalCommandRouter` maps the command to direct answers and/or typed tool calls, each executed through `executeWithSafety(...)`.
   - **LLM Path:** Builds a system prompt combining `systemPersona`, specialist role summary, active `AutonomyMode`, recalled memories, and redacted screen summary. Iterates up to `maxSteps` (default `12`, clamped to `1..25` in the orchestrator loop; `SettingsStore` clamps saved values to `1..30`):
     - Calls `MultiProviderLlmClient.complete(...)` with all 52 tool definitions. Transient retryable errors (`429` or `5xx`) trigger one retry after `1500ms`.
     - Deduplicates `AssistantToken` emissions when streamed via callback vs. returned whole.
     - Executes each returned `ToolCallRequest` sequentially through `SafetyGuardian` → `ToolRegistry` → `AuditLog`.
     - Refreshes `activePackage` whenever `read_screen` succeeds so subsequent risk checks inspect the current foreground app.
     - Appends tool outputs (or `ERROR: ...`) back into the conversation until the model responds without tool calls or hits `maxSteps`.
5. **Completion, Audit & Speech:**
   - Persists the assistant reply in Room, emits `AgentEvent.Completed`, and optionally speaks a markdown-stripped summary (`take(360)`) via `VoiceEngine`.
   - Every tool decision (`AUTO_ALLOWED`, `APPROVED`, `DENIED`, `BLOCKED`) and outcome is saved in `audit_logs`.

---

## Safety Guardian Risk Matrix

`SafetyGuardian.evaluate()` classifies every tool call into an effective `RiskLevel` and applies the configured `AutonomyMode`.

| Effective `RiskLevel` | Examples & Dynamic Escalation Rules | `ASK_ALWAYS` | `BALANCED` *(default)* | `AUTONOMOUS_SAFE` |
| --- | --- | --- | --- | --- |
| **`BLOCKED`** | `factory_reset`, `wipe_device`, `confirm_payment`; destructive patterns (`rm -rf`, `mkfs`, `dd if=`, `factory reset`, `erase all data`, `wipe data`, `reboot bootloader`, fork bombs, `chmod -R 777 /`); typing passwords, CVVs, PINs, OTPs, secret keys, or 13–19 digit card numbers; payment confirmations / UPI PIN entry; uninstalling/disabling security apps (Play Protect, antivirus, device admin, Find My Device). | **Refuse (always)** | **Refuse (always)** | **Refuse (always)** |
| **`HIGH`** | Direct `place_call` (`direct=true`), `compose_sms`, `compose_email`, `run_termux_command`, `shell_exec`; UI/browser commit actions matching high-stakes verbs (`send message`, `send email`, `send sms`, `submit`, `confirm order`, `confirm purchase`, `buy now`, `place order`, `checkout`, `pay now`, `transfer funds`, `wire transfer`, `delete account`, `uninstall`, `remove permanently`, `publish`, `post publicly`); typing or clicking inside financial/payment apps (`gpay`, `phonepe`, `paytm`, `bhim`, `upi`, `bank`, `wallet`, `paypal`, `venmo`, `stripe`, `cashapp`, `binance`, `coinbase`, `zerodha`, `groww`, `cred`). | **Ask approval** | **Ask approval** | **Ask approval** |
| **`MEDIUM`** | Destructive deletions (`studio_delete_file`, `memory_delete`); sensitive/external actions (`open_url`, `share_text`, `set_clipboard`, `open_system_setting`, dialer `place_call`); third-party UI mutations; benign device controls (`open_app`, `adjust_volume`, `set_flashlight`, `set_alarm`, `set_timer`). | **Ask approval** | **Ask** if deletion, sensitive/external tool, or UI mutation outside `com.ansu.ai`; **Allow** benign controls | **Ask** only for `studio_delete_file` & `memory_delete`; **Allow** the rest |
| **`LOW`** | Pure read-only tools (`read_screen`, `get_battery`, `get_device_info`, `list_apps`, `get_clipboard`, `memory_search`, `memory_list`, `macro_list`, `browser_read_page`, `studio_list_projects`, `studio_read_file`) and benign local mutations (e.g., annotations, saving memory/studio files). | **Allow** pure read-only; **Ask** mutating tools | **Auto-allow** | **Auto-allow** |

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
