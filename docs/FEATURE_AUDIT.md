# Ansu AI — Feature Audit & Skydive Comparison Matrix

This document provides a strictly honest, feature-by-feature comparison of **Ansu AI** (standalone native Android agent, Wave C state) against [OpenAI Skydive](https://openai.com/index/meet-skydive/) and the core Android assistant capabilities implemented in this repository.

---

## Status Legend

Only the following five statuses are used in this matrix:

| Status | Meaning |
| --- | --- |
| **`WORKING`** | Implemented in production Kotlin code and verified by Gradle build (`assembleDebug`), Android Lint (`lintDebug`: **0 errors**), **0 Kotlin warnings**, and **75/75** passing JVM unit/E2E tests. *(Live runtime verification on a physical Android phone is pending; see row below.)* |
| **`FIXED`** | Was missing, incomplete, or failing lint/compilation in earlier waves and is now implemented and verified in the current build (`testDebugUnitTest assembleDebug lintDebug`). |
| **`PARTIAL`** | Working on Android using permitted OS APIs and free/zero-key stacks, with documented platform or free-tier limitations compared to desktop Skydive. |
| **`MISSING`** | Not yet implemented in this codebase. |
| **`BLOCKED`** | Intentionally refused by safety policy, blocked by Android OS security restrictions (never bypassed), or unavailable in this headless VM build environment. |

---

## Summary Snapshot

- **Gradle Build & Lint:** `gradle -p . --no-daemon testDebugUnitTest assembleDebug lintDebug` → **`BUILD SUCCESSFUL`**
- **Kotlin Warnings:** **0** (`:app:compileDebugKotlin` and `:app:compileDebugUnitTestKotlin`)
- **Android Lint:** **0 errors**, **70 non-blocking warnings** (e.g., `GradleDependency`: 39, `UnusedResources`: 8, `DrawAllocation`: 4, `SetTextI18n`: 4)
- **JVM Tests:** **75 / 75 passed** across **10 test suites** (0 failures, 0 errors), including 5 end-to-end orchestration tests in `EndToEndAgentTest`
- **Typed Tools:** **67** registered JSON-Schema tools across 8 `AgentRole`s (`SCREEN` 13, `ORCHESTRATOR` 6, `PHONE` 16, `BROWSER` 8, `CODER` 7, `FILES` 6, `DOCS` 5, `MEMORY` 6)
- **APK:** `app/build/outputs/apk/debug/app-debug.apk` (**18,751,521 bytes**)
- **Static Hygiene:** **0 hits** in `app/src/main/java` for `TODO`/`FIXME`, `NotImplemented`, `HttpLoggingInterceptor`, API-key logging, `println`, `fake`/`mock`/`stub`, or empty `onClick = {}`

---

## Feature-by-Feature Matrix

| # | Capability | Status | Implementation in Ansu AI | Notes / Comparison vs. Skydive |
| --- | --- | --- | --- | --- |
| 1 | **Standalone Android (no PC/laptop required)** | `WORKING` | Entire agent, Room DB, WebView browser, Code Studio, OOXML/PDF builder, voice, and floating overlay run directly inside `com.ansu.ai` over Wi-Fi or mobile data. | Works completely standalone on Android 8.0+ (`minSdk 26`, `targetSdk 35`). |
| 2 | **Real-time Voice I/O & Barge-In** | `PARTIAL` | `VoiceEngine` (`SpeechRecognizer` partial results + RMS audio meter + sentence-chunked `TextToSpeech` + instant barge-in cancellation + `setPaused` guard). | Uses Android's turn-based STT/TTS + REST LLM loop instead of OpenAI's proprietary continuous bidirectional audio/video token stream. |
| 3 | **Always-on custom wake-word ("Hey Ansu")** | `MISSING` | Voice activation currently uses tap-on-orb / tap-mic or the optional `autoListen` loop with backoff while active. | No offline wake-word DSP/hotword model is bundled yet. |
| 4 | **Multilingual Support (English / Hindi / Hinglish)** | `FIXED` | Added `AssistantLanguage` (`AUTO_HINGLISH`, `ENGLISH_IN`, `HINDI_IN`, `ENGLISH_US`), `VoiceEngine.setLanguage` (per-chunk Devanagari TTS detection `\u0900..\u097F` + one-shot locale fallback), Hindi app aliases in `PhoneToolsExecutor`, Devanagari/Hinglish extraction in `MemoryExtractor`, English/Hindi/Hinglish routing in `LocalCommandRouter`, and language-matched system prompts. | Verified by `MemoryExtractorTest` (15/15), `LocalCommandRouterTest` (10/10), `SafetyGuardianTest` (9/9), and `EndToEndAgentTest` (5/5). |
| 5 | **Live Continuous Screen Vision (`MediaProjection`)** | `FIXED` | `ScreenCaptureService` (`foregroundServiceType="mediaProjection"`, Android 14+ safe `startForeground` order, `MediaProjection.Callback` registered before `createVirtualDisplay`) streams rolling **in-memory** JPEG frames (≤720px, quality 60, never saved to disk), reused when `<5s` old. | Replaces rate-limited screenshot-only capture. Falls back cleanly to Accessibility `takeScreenshot()` when `MediaProjection` is not active. |
| 6 | **Accessibility Screen Reading & Control** | `WORKING` | `AnsuAccessibilityService` (`ScreenControllerHolder`) reads up to 150 meaningful UI nodes with `labeledBy`/`hintText` context, performs tap/long-press/swipe/scroll/type/global actions, and scales durations by `actionSpeed`. | Cannot read/capture `FLAG_SECURE` windows or lock screens (see Android OS restrictions below). |
| 7 | **Continuous Screen Watch Loop** | `FIXED` | `AgentOrchestrator` delays `(450L / actionSpeed).coerceIn(150L, 1200L)` after mutating actions and, when `continuousScreenWatch` is enabled, captures a fresh snapshot/live frame and appends `LIVE SCREEN UPDATE` to the next LLM turn. | Gives closed-loop visual feedback similar to Skydive's continuous screen awareness over standard REST APIs. |
| 8 | **Sensitive Data Redaction** | `WORKING` | `SensitiveDataRedactor` masks `isPassword` nodes (`[REDACTED_PASSWORD]`), 13–19 digit card numbers (`[REDACTED_CARD]`), and OTP/PIN/CVV/UPI/secret values (`[REDACTED]`) including nearby label/resourceId context. | Verified by `SensitiveDataRedactorTest` (7/7). |
| 9 | **Expressive Floating Companion Character** | `FIXED` | `FloatingOrbView` (`70dp`) and in-app `AssistantOrb` render an original obsidian/cyan/violet companion pod with blinking eyes and animations across all 8 states (`IDLE`, `LISTENING`, `THINKING`, `SPEAKING`, `ACTING`, `PAUSED`, `AWAITING_APPROVAL`, `ERROR`), plus **Open Assistant** CTA. | Matches Skydive's persistent, expressive visual companion presence over any app. |
| 10 | **Minimize to Edge-Docked Pill & Live Indicators** | `FIXED` | `FloatingAssistantService` double-tap (or `Min` button / `minimize_assistant` tool) shrinks the companion into a translucent `16dp × 60dp` edge-docked glowing handle pill; single-tap expands back. Live state indicator pills stay visible during active states. | Prevents the overlay from blocking content while keeping one-tap access and clean `Stop` controls. |
| 11 | **On-Screen Annotations & Virtual AI Cursor** | `FIXED` | `AnnotationOverlayManager` draws animated non-touchable `CIRCLE`, `RECT`, `ARROW`, `LABEL`, `RIPPLE`, and **`CURSOR`** (gliding virtual AI pointer emitted before screen clicks/gestures) with user-customizable accent, text, and background colors (`configure_annotations` + Settings chips). | Provides real-time visual transparency showing exactly where the agent intends to act. |
| 12 | **Pause / Resume / Interrupt Controls** | `FIXED` | `AgentOrchestrator.pauseTask()` / `resumeTask()` / `cancelCurrentTask()` with `awaitIfPaused(requestId)` gating before every LLM call and tool execution; exposed in `AssistantScreen`, floating command bar, and persistent notification. | Verified by `AgentOrchestratorTest` (4/4) and `EndToEndAgentTest` (5/5). |
| 13 | **Live Mid-Task Correction / Steering** | `FIXED` | `AgentOrchestrator.injectCorrection(feedback)` queues user text in a `ConcurrentLinkedQueue`, interrupts TTS, auto-resumes if paused, and injects `USER LIVE CORRECTION: ...` ahead of the next LLM turn without losing task progress. | Wired from both in-app composer and floating command bar while `isRunning \|\| isPaused`. |
| 14 | **Manual Takeover Auto-Pause** | `FIXED` | `AnsuAccessibilityService` detects user clicks/scrolls (`TYPE_VIEW_CLICKED`/`TYPE_VIEW_SCROLLED`) outside Ansu's package `>1100ms` after Ansu's last self-action while `ACTING`, triggering `orchestrator.manualTakeover(...)` (also available via explicit **Take Over** button). | Yielding priority immediately ensures human touch always overrides AI automation. |
| 15 | **Adjustable Action Speed (`0.5×–2.0×`)** | `FIXED` | `AiSettings.actionSpeed` scales Accessibility gesture durations (`(baseMs / actionSpeed).coerceIn(80, 1800)`) and orchestrator post-action settle delays, tunable via Settings slider or `set_action_speed` tool. | Lets users slow down to watch/teach or speed up routine flows. |
| 16 | **Stuck-Loop Detection & Error Recovery** | `FIXED` | `AgentOrchestrator` tracks repeated `(toolName, argsJson)` failures or unchanged `screenHash` on mutating tools, injecting `RECOVERY HINT` at count 2 and stopping cleanly with an explanation at count 3. | Prevents infinite retry loops on unresponsive UIs. |
| 17 | **Structured Observe → Plan → Execute → Verify** | `FIXED` | `AgentOrchestrator` emits explicit `Observe`, `Plan`, tool-execution, and `Verify` lifecycle steps in both offline and LLM loops, and instructs structured reasoning in `buildSystemPrompt`. | Visible live inside the collapsible Agent Steps timeline. |
| 18 | **Multi-App Workflow Chaining** | `FIXED` | `LocalCommandRouter` chains multi-step offline intents (e.g., `"open youtube and search for ..."`, `"open chrome and go to ..."`, `"open <app> and scroll down"`, `"build a <type> app and preview it"`), while LLM mode chains arbitrary sequences across all 67 tools. | Supports up to `maxSteps` (`1..25` in orchestrator loop, default `12`). |
| 19 | **Phone & Communication Controls** | `PARTIAL` | `PhoneToolsExecutor` handles 16 `PHONE` tools (apps, alarms/timers, flashlight, battery/device info, volume, clipboard, settings, URLs, sharing, `ACTION_DIAL`/gated `ACTION_CALL`, SMS/email intents). | Opens Android composer intents (`smsto:`, `mailto:`) rather than silently sending SMS/emails; direct calling requires `CALL_PHONE` + `HIGH` approval. |
| 20 | **Built-in Browser & Zero-Key Web Research** | `FIXED` | `AgentBrowserEngine` wraps an attachable `WebView` (DOM indexing `data-ansu-idx`, click/fill/scroll/JS, screenshot, console buffer, headless fetch fallback) plus **`researchWeb()`** parsing DuckDuckGo HTML results (`web_research` tool + Browser **Research** tab). | Zero API key required; works over mobile data or Wi-Fi. |
| 21 | **Code & App Builder Studio** | `PARTIAL` | `CodeStudioEngine` manages multi-file projects with 6 offline templates (`web_app`, `todo_app`, `calculator`, `canvas_game`, `python_cli`, `android_compose`), live sandboxed `WebView` preview with JS console bridge, ZIP export (`FileProvider`), and Termux run intents. | Web templates run natively live on-device; native Android/Kotlin and Python execution are exported as ZIP or handed off to Termux (no on-device Gradle/JVM compiler). |
| 22 | **Office Document Studio (`.docx`/`.xlsx`/`.pptx`/`.pdf`)** | `FIXED` | Pure-Kotlin `OoxmlBuilder` + `DocumentStudioEngine` generate valid `.docx`, `.xlsx`, `.pptx`, `.csv`, `.html`, `.md`, `.txt`, and native multi-page A4 `PdfDocument` `.pdf` files with UTF-8/Devanagari support, `MediaStore` export to `Downloads/AnsuAI`, and `FileProvider` sharing. | Zero external JARs or paid APIs; verified by `DocumentStudioTest` (8/8) and `EndToEndAgentTest` (5/5). |
| 23 | **Sandboxed Workspace File Manager** | `FIXED` | `FileManagerEngine` (`filesDir/ansu_workspace/`) + `FileManagerPathGuard` (blocks `..`, absolute paths, Windows drives, null bytes, sibling-prefix tricks, and symlink escapes) + 6 `FILES` tools + Studio `WorkspaceFilesDialog`. | Verified by `FileManagerTest` (5/5) and `SafetyGuardianTest` (9/9). |
| 24 | **Persistent Memory, Audit Log & Macros** | `WORKING` | Room SQLite (`ansu_ai.db`) persists `chat_messages`, `memories` (with auto-extraction in English/Hindi/Hinglish + Unicode-safe relevance ranking), `audit_logs`, and `workflow_macros`. | Local-only storage; no cloud telemetry backend. |
| 25 | **Safety Guardian & Human-in-the-Loop Approvals** | `FIXED` | `SafetyGuardian` enforces `BLOCKED` / `HIGH` / `MEDIUM` / `LOW` across `ASK_ALWAYS` / `BALANCED` / `AUTONOMOUS_SAFE`. `file_delete`, `doc_delete`, and `studio_delete_file` are always `HIGH`; English + Hindi/Hinglish payment/OTP/password/traversal patterns are `BLOCKED`. | Approvals suspend on `CompletableDeferred` shared across in-app UI and floating approval card. |
| 26 | **Free-Tier, Offline & Custom LLM Providers** | `WORKING` | Supports zero-key `LOCAL_OFFLINE` (`LocalCommandRouter`), Google Gemini free tier, Groq, OpenRouter free models, Ollama (local/LAN, no key), and custom OpenAI-compatible endpoints (`MultiProviderLlmClient`). | API keys stay in `ansu_settings.xml` (excluded from backups & device transfers) and are never logged. |
| 27 | **Android OS Security Boundaries & Payments** | `BLOCKED` | Intentionally never bypassed: `FLAG_SECURE` banking/DRM screens, lock screens, silent SMS/calls, password/CVV/OTP/card auto-fill, payment confirmation, UPI PIN entry, factory reset, root commands, and disabling security apps. | Enforced by both Android OS security and `SafetyGuardian`. |
| 28 | **Physical-Device Live E2E Testing** | `BLOCKED` | Not executable in this remote Linux VM because no physical Android phone, emulator, or `/dev/kvm` is attached. | All JVM unit/E2E tests (75/75), `assembleDebug`, and `lintDebug` (0 errors) pass; install `app-debug.apk` on a real device to validate permissions, `MediaProjection`, Accessibility gestures, overlays, and live voice. |

---

## Lint & Quality Bugs Fixed During Wave C Verification

Both errors surfaced by the first `lintDebug` run were fixed and verified clean (`0 errors`, `0 Kotlin warnings`):

| Issue | File | Fix Applied | Status |
| --- | --- | --- | --- |
| 4× `[NewApi]` on `TakeScreenshotCallback`, `screenshot.hardwareBuffer`, `Bitmap.wrapHardwareBuffer`, `screenshot.colorSpace` | `app/src/main/java/com/ansu/ai/accessibility/AnsuAccessibilityService.kt` | Extracted the API 30+ `withTimeoutOrNull`/`suspendCancellableCoroutine` block into `@RequiresApi(Build.VERSION_CODES.R) private suspend fun captureScreenshotApi30(): String?` behind an explicit SDK version guard. | `FIXED` |
| 1× `[JavascriptInterface]` on anonymous `Any`-typed bridge object | `app/src/main/java/com/ansu/ai/studio/CodeStudioEngine.kt` | Replaced the anonymous `object` with concrete `inner class ConsoleJsBridge` containing `@JavascriptInterface fun postMessage(level: String, message: String)` and typed `val consoleJsBridge: ConsoleJsBridge`. | `FIXED` |
| Prior Wave B warnings (`scaledDensity` deprecation & `ExperimentalCoroutinesApi` opt-in) | `AnnotationOverlayManager.kt`, `AgentOrchestratorTest.kt` | Replaced deprecated `scaledDensity` with `TypedValue.applyDimension(COMPLEX_UNIT_SP, ...)` and added `@OptIn(ExperimentalCoroutinesApi::class)`. | `FIXED` |
