# Root Cause Analysis — Ansu AI (`v0.3.0` → `v0.6.0-alpha`)

This document tracks every verified root cause identified and fixed in the codebase, distinguishing JVM/build-verified fixes from items that still require physical Android device testing.

---

## Phase 1–7 Reliability & Core Execution Fixes (`v0.6.0-alpha`, `versionCode = 7`)

### Voice Engine (`VoiceEngine.kt`, `Interfaces.kt`, `AppContainer.kt`)
- **BUG-V1 — Implicit boolean voice states hid processing/stopped/error conditions (`HIGH`)**
  - **Root cause:** `VoiceEngine` only exposed `isListening` and `isSpeaking` booleans; when `onEndOfSpeech()` fired, the UI fell back to `IDLE`, and errors / user stops were collapsed into `IDLE` (including `AppContainer.startVoiceCapture().onError` calling `OverlayBridge.updateState(AssistantState.IDLE, message)`).
  - **Fix:** Added `@Serializable enum class VoiceSessionState` (`IDLE`, `LISTENING`, `PROCESSING`, `SPEAKING`, `STOPPED`, `ERROR`), exposed `sessionState: StateFlow<VoiceSessionState>` and `lastError: StateFlow<String?>`, wired explicit state transitions in `VoiceEngine`, and updated `AppContainer` to mirror `sessionState` and `lastError` directly onto `OverlayBridge`.
- **BUG-V2 — Missing `AudioFocus` coordination with media/calls/TTS (`HIGH`)**
  - **Root cause:** `VoiceEngine` did not request or abandon `AudioManager` focus during TTS playback or listen for `AUDIOFOCUS_LOSS`.
  - **Fix:** Added `AudioFocusRequest` (`AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK`, `USAGE_ASSISTANT` / `CONTENT_TYPE_SPEECH`) on TTS start, auto-stop on `AUDIOFOCUS_LOSS`/`AUDIOFOCUS_LOSS_TRANSIENT`, and focus abandonment on completion, stop, or error.
- **BUG-V3 — Barge-in TTS echo bled into `SpeechRecognizer` (`MEDIUM`)**
  - **Root cause:** Calling `SpeechRecognizer.startListening()` immediately after `TextToSpeech.stop()` risked capturing the trailing TTS echo on device speakers.
  - **Fix:** Added `BARGE_IN_ECHO_GUARD_MS = 120L` settle delay after stopping active TTS before opening the recognizer session.
- **BUG-V4 — Dropped `onDone` callback in chunked TTS (`MEDIUM`)**
  - **Root cause:** `enqueueChunkedSpeech()` only attached `onDone` to `index == chunks.lastIndex`. If the last chunk failed `engine.speak()`, `onDone` was silently dropped and downstream orchestrator state could stall in `SPEAKING`.
  - **Fix:** Tracks `lastQueuedUtteranceId` across successfully queued chunks and attaches `onDone` to it; if zero chunks queue, abandons audio focus, sets `VoiceSessionState.ERROR`, and invokes `onDone` immediately.
- **BUG-V5 — Incomplete recognizer recovery & missing offline STT fallback (`HIGH`)**
  - **Root cause:** `SpeechRecognizer` was only recreated on `ERROR_RECOGNIZER_BUSY` / `ERROR_CLIENT`, leaving poisoned sessions after `ERROR_AUDIO`, `ERROR_SERVER`, or `ERROR_NETWORK_TIMEOUT`. Network errors did not attempt on-device fallback.
  - **Fix:** Added single automatic retry with `EXTRA_PREFER_OFFLINE = true` (`offlineFallbackAttempted`) on network/server errors and full `destroyRecognizer()` recovery for `ERROR_RECOGNIZER_BUSY`, `ERROR_CLIENT`, `ERROR_AUDIO`, `ERROR_SERVER`, and `ERROR_NETWORK_TIMEOUT`.

### Accessibility & Screen Intelligence (`AnsuAccessibilityService.kt`)
- **BUG-A1 — No snapshot staleness detection (`HIGH`)**
  - **Root cause:** `ScreenControllerHolder` held `_currentSnapshot` with no check against elapsed age or newer window/content events.
  - **Fix:** Added `foregroundPackage`, `lastEventTimestampMs`, `onWindowEvent(eventPackage, eventType, nowMs)` (forwarded for both `TYPE_WINDOW_STATE_CHANGED` and `TYPE_WINDOW_CONTENT_CHANGED`), and `isSnapshotStale(maxAgeMs = 4000L, nowMs)`. `_foregroundPackage` clears on `detach()`.
- **BUG-A2 — Blind stale coordinate fallback tap (`HIGH`)**
  - **Root cause:** When `findMatchingLiveNode()` failed inside `clickNodeInternal()`, it unconditionally tapped the saved `(centerX, centerY)` even if the user switched apps or the UI changed.
  - **Fix:** Guarded the coordinate fallback to refuse tapping when `target.packageName != currentPkg` or `ScreenControllerHolder.isSnapshotStale(maxAgeMs = 8000L)`.
- **BUG-A3 — Swallowed `takeScreenshot()` error codes (`MEDIUM`)**
  - **Root cause:** `takeScreenshot().onFailure(errorCode)` only logged to Logcat, giving users and the UI no explanation for throttling, missing access, or `FLAG_SECURE` windows.
  - **Fix:** Added `lastScreenshotError: StateFlow<String?>` populated with human-readable reasons for `NO_ACCESSIBILITY_ACCESS`, `INTERVAL_TIME_SHORT`, `INVALID_DISPLAY`, `INTERNAL_ERROR`, and protected/other codes; cleared on success.
- **BUG-A4 — Accessibility taps did not drive the live cursor overlay (`MEDIUM`)**
  - **Root cause:** `tapInternal`, `longPressInternal`, and `clickNodeInternal` executed silently without displaying cursor/ripple feedback on the floating overlay.
  - **Fix:** Added `ScreenControllerHolder.emitCursorFeedback(x, y, label)` emitting `AnnotationKind.CURSOR` + `RIPPLE` when `OverlayBridge.isOverlayVisible.value` is true.

### Phone Control (`PhoneToolsExecutor.kt`, `AppContainer.kt`)
- **BUG-P1 — `openApp()` reported success without checking foreground app (`MEDIUM`)**
  - **Root cause:** `openApp()` returned `"Opened <app>"` immediately after `startActivitySafe()` returned without throwing, even if Android background-launch limits blocked the transition or the app failed to come to foreground.
  - **Fix:** Added optional `foregroundPackageVerifier` (wired to `ScreenControllerHolder.foregroundPackage` when Accessibility is connected) and `launchAndVerifyApp()`, polling up to `8 × 100 ms` and honestly reporting `"foreground verified"`, `"foreground is still '<pkg>'"`, or `"foreground unverified"`.

### Orchestrator & Floating Companion (`AgentOrchestrator.kt`, `FloatingAssistantService.kt`)
- **BUG-R1 — Fake success when fast-path, offline, or stuck-loop actions failed (`CRITICAL`)**
  - **Root cause:** `executeLocalRoute()`, `runOfflineFlow()`, and `runLlmLoop()` returned only a `String` message; `runOrchestration()` unconditionally emitted `StepStatus.DONE` and `AgentEvent.Completed` even when a tool failed, was blocked by `SafetyGuardian`, hit a 3× stuck-loop abort, or exhausted `maxSteps` with no final answer.
  - **Fix:** Changed `executeLocalRoute()`, `runOfflineFlow()`, and `runLlmLoop()` to return `Pair<String, Boolean>` (`reply to failedOrIncomplete`). When `true`, `AgentOrchestrator` emits `StepStatus.FAILED`, `AgentEvent.ErrorEvent`, and `AssistantState.ERROR` — never `StepStatus.DONE` or `AgentEvent.Completed`.
- **BUG-O1 — Stale annotations remained on pause/takeover/cancel & `SUCCESS` lacked pill label (`LOW-MEDIUM`)**
  - **Root cause:** `pauseTask()`, `manualTakeover()`, and `cancel()` did not call `overlayController?.clearAnnotations()`; `FloatingAssistantService.defaultStateIndicator()` omitted `AssistantState.SUCCESS`.
  - **Fix:** Cleared annotations on pause, takeover, and cancel, and added `AssistantState.SUCCESS -> "Done"`.

### Streaming Tool Calls (`LlmClients.kt`)
- **BUG-L1 — SSE streaming disabled whenever `tools` were present (`MEDIUM`)**
  - **Root cause:** `OpenAiCompatClient.completeInternal()` gated streaming with `tools.isEmpty()`, preventing incremental token streaming during agentic turns.
  - **Fix:** Enabled streaming with `tools.isNotEmpty()`, added `OpenAiToolCallDelta` + `OpenAiToolCallAccumulator` (`TreeMap<Int, BuilderState>`), and parsed `delta.tool_calls`. Hardened mid-stream `IOException` handling so truncated/invalid JSON tool call arguments trigger an error & clean retry instead of executing malformed JSON.

---

## Earlier Audited Root Causes (`v0.4.0-alpha` → `v0.5.1-alpha`)

### NVIDIA NIM & OpenAI-Compatible Fixes (`v0.5.1-alpha`)
- **Missing `ProviderType.NVIDIA` & short timeouts:** Added `NVIDIA` (`https://integrate.api.nvidia.com/v1`, `thinkingmachines/inkling-2-mini`), normalized `/v1/chat/completions` without duplicating `/v1`, raised OkHttp timeouts (`30s` connect / `120s` read / `30s` write / `150s` call), sent `reasoning_effort: "low"`, used `stream: false` + `max_tokens: 128` for `testConnection()`, separated `reasoning_content`/`reasoning` from final `content`, added bounded exponential-backoff retry (`maxRetries = 2`, honoring `Retry-After`), parsed JSON + RFC 7807 + plain-text error bodies (live NVIDIA returns plain-text `HTTP 401 "Unauthorized access"` when unauthenticated), and fixed missing `KEY_SPEED_MODE` write in `SettingsStore.saveLocked()`.

### Speed Optimization Fixes (`v0.5.0-alpha`)
- **LLM called for simple deterministic commands:** Routed simple commands through `LocalCommandRouter` first (bypassing DB/memory/LLM waits) with `NON_APP_OPEN_TARGETS` guard preventing `"start task"` from matching `open_app("task")`.
- **Sequential context gather & oversized tool schema:** Parallelized memory/history/snapshot loading via `coroutineScope { async }` and added dynamic tool subsetting (`68` tools / `16,047 B` → `15` tools / `3,102 B`, `-80.7%`).
- **Static frame re-encoding & `FloatingOrbView` draw allocations:** Added FNV-1a frame-diff skip, reusable bitmap/buffer, adaptive `540px/q55` vs `720px/q65`, and cached gradients (`DrawAllocation` `4 → 0`, `DefaultLocale` `2 → 0`).

### Security, Privacy & Reliability Fixes (`v0.4.0-alpha`)
1. **`SensitiveDataRedactor` `StackOverflowError` & JSON corruption (`CRITICAL`):** Replaced recursive regexes with linear O(n) scanners; added ZWJ/zero-width normalization and `api_key`/`token` coverage.
2. **`SettingsStore` crypto error masking & cross-provider leakage (`HIGH`):** Preserved `isEncryptionDegraded` and legacy key on failed encrypt/decrypt; isolated per-provider `model`/`baseUrl`.
3. **`modelSupportsVision()` false positives (`MEDIUM`):** Blocked `realtime`/`claude-1`/`claude-2` and bare version matches.
4. **Plaintext audit logs & unconsented screenshot uploads (`HIGH`):** Redacted tool args/outputs via `SensitiveDataRedactor.redactForLog()`; gated cloud screenshots behind `allowRemoteScreenUpload` (default `false`) + `modelSupportsVision()`.
5. **Gemini API key in query string (`MEDIUM`):** Moved key to `x-goog-api-key` HTTP header.
6. **Annotation `RECT` coordinate offset & false success (`MEDIUM`):** Fixed top-left vs center math and missing-target error return.
7. **Silent browser research errors & missing Downloads search (`MEDIUM`):** Propagated HTTP/CAPTCHA/offline errors honestly; added `MediaStore` `searchDownloads`.
8. **PPT JSON injection & no-op voice pause/resume (`MEDIUM`):** Fixed JSON serialization and intercepted direct pause/resume/stop before cancelling active task.
9. **TTS locale cache bug & clipboard wipe (`LOW-MEDIUM`):** Cached actual resolved locale; restored user clipboard after fallback paste.
10. **`MemoryRepositoryImpl` cancellation swallowing & unguarded `Log.w` (`LOW`):** Preserved `CancellationException`.
11. **Retired default cloud model IDs (`MEDIUM`):** Delegated UI presets to `ProviderType.presetModels`.

---

## Local STT & On-Device OCR Evaluation (Not Bundled in `v0.6.0-alpha`)
- **Sherpa-ONNX / Vosk (Local Offline STT):** Both require bundling native JNI `.so` libraries plus ~25–70+ MB per language model (EN/HI), which would drastically bloat the APK (currently `1.81 MiB` release R8 / `17.84 MiB` debug) and cannot be accuracy-tested without a physical microphone. Current approach keeps Android's zero-size `SpeechRecognizer` with automatic `EXTRA_PREFER_OFFLINE` fallback; downloadable Sherpa-ONNX/Vosk language packs are recommended only as an optional future module validated on a real phone.
- **On-Device OCR (e.g., ML Kit Text Recognition):** Not yet bundled in `v0.6.0-alpha`; screen reading relies on the Android Accessibility UI hierarchy tree plus consent-gated `MediaProjection`/API 30 `takeScreenshot()` for vision-capable models.
