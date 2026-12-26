# Root Cause Analysis — Ansu AI Audit (`v0.3.0` → `v0.4.0-alpha`)

1. **`SensitiveDataRedactor` `StackOverflowError` crashes & JSON corruption (`CRITICAL`)**
   - **Root cause:** Recursive regex alternations `((?:\\.|[^"\\])+)`, `(?:$CARD_SEP?$DIGIT){12,}`, and nested `+` in `UNQUOTED_TOKEN` overflowed JVM call stacks at 1.8–4 KB; `UNQUOTED_TOKEN` swallowed escape backslashes before `\"` in double-encoded JSON.
   - **Additional root causes:** `replaceCards()` and `CVV_KEYWORD_REGEX` skipped zero-width normalization; `redactSecretAssignmentsLinear` initially missed ZWJ inside Devanagari keywords (`पास\u200Dवर्ड`); `SECRET_ASSIGN_KW` omitted `api_key`/`token`/`access_token`/`auth_token`.

2. **`SettingsStore` crypto error masking, legacy key deletion & cross-provider leaks (`HIGH`)**
   - **Root cause:** Unrelated `save()` calls evaluated `unchanged = true` even after a prior `encrypt()` failed (falsely clearing `isEncryptionDegraded`), and unconditionally removed `KEY_API_KEY` even when decrypt/encrypt failed. On provider switch via `LOCAL_OFFLINE`, stale `model`/`baseUrl` leaked into other providers (including cleartext `http://127.0.0.1:11434` into `GEMINI`) and tapping a provider chip in `SettingsScreen` reset custom saved values back to defaults.

3. **`modelSupportsVision()` false positives (`MEDIUM`)**
   - **Root cause:** `NON_VISION_MODALITY_REGEX` omitted `realtime` and legacy `claude-1`/`claude-2`; `VISION_TOKEN_REGEX` matched bare `4.1`/`4.5` on non-GPT text models.

4. **Plaintext audit logs & unconsented cloud screenshot upload (`HIGH`)**
   - **Root cause:** `AgentOrchestrator.logAudit()` persisted raw `call.argsJson` and `outputSummary` into Room SQLite without calling `SensitiveDataRedactor.redactForLog()`; `captureContextSnapshot()` sent screenshots to cloud providers without checking `allowRemoteScreenUpload` or `modelSupportsVision()`.

5. **Gemini API key passed in URL query string (`MEDIUM`)**
   - **Root cause:** `GeminiClient.complete()` appended `?key=$encodedKey` to the URL instead of using the `x-goog-api-key` HTTP header, increasing leakage risk via proxies/crash reports.

6. **Annotation `RECT` coordinate offset & false success (`MEDIUM`)**
   - **Root cause:** `AnnotationOverlayManager.drawRectAnnotation()` treats `(x, y)` as top-left, while `ToolRegistry.annotate_screen` passed `node.centerX`/`centerY`. When `target_text` was not found and coordinates defaulted to `(0, 0)`, it still drew and reported success.

7. **Silent failures & missing Downloads search (`MEDIUM`)**
   - **Root cause:** `AgentBrowserEngine.researchWeb()` caught all exceptions / non-2xx responses and returned `emptyList()`, masquerading HTTP 429/403/CAPTCHA/offline as `"No results found"`. `LocalCommandRouter` had no Downloads route and `FileManagerEngine` only searched app-private `filesDir/ansu_workspace`.

8. **PPT JSON injection & no-op voice pause/resume (`MEDIUM`)**
   - **Root cause:** `LocalCommandRouter` interpolated raw `$title` into a JSON string template for presentations, breaking on quotes/backslashes. Voice `"ruko"`/`"pause"`/`"chalu karo"`/`"resume"` ran after `submitCommand()` already cancelled the active task and returned empty tool lists.

9. **TTS locale cache bug & clipboard wipe (`LOW-MEDIUM`)**
   - **Root cause:** `VoiceEngine.applyTtsLocale()` cached the *desired* locale tag even when `setLanguage()` fell back to `en-IN`/`en-US`. `AnsuAccessibilityService.pasteViaClipboard()` overwrote the user's clipboard permanently after fallback paste.

10. **`MemoryRepositoryImpl` cancellation swallowing & unguarded Android `Log.w` (`LOW`)**
    - **Root cause:** `runCatching` caught `CancellationException` in suspending audit prune calls, and direct `android.util.Log.w(...)` could throw `RuntimeException: Stub!` in pure JVM unit tests.

11. **Retired 2025/2026 default cloud model IDs (`MEDIUM`)**
    - **Root cause:** `SettingsScreen.modelPresetsFor()` hardcoded retired IDs (`gemini-2.0-flash`, `gemini-1.5-flash`, `llama-3.3-70b-versatile`) instead of delegating to `ProviderType.presetModels`.
