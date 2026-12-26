# End-to-End Test Report — Ansu AI (`v0.4.0-alpha`)

**Command Executed:** `gradle -p . --no-daemon testDebugUnitTest lintDebug assembleDebug assembleRelease`  
**Result:** **`BUILD SUCCESSFUL in 4m 38s`** (`106` actionable tasks)

## Executed & Passing Automated Suites (`108/108` Passed, `0` Failed, `0` Errors, `0` Skipped)

| Suite | Passed | Duration | Scope |
|---|---|---|---|
| `SensitiveDataRedactorTest` | 22/22 | `0.872s` | Passwords, Luhn cards, Devanagari/Arabic-Indic digits, ZWSP/ZWJ bypasses, escaped/nested JSON validity, API keys/JWT/Bearer, 25–60 KB non-overflow stress |
| `SettingsStoreTest` | 18/18 | `0.385s` | Keystore cipher contract, `pendingEncryptProviders`, legacy key preservation, deferred plaintext upgrade, cross-provider isolation via `LOCAL_OFFLINE`, tightened `modelSupportsVision()`, `RuntimeMetrics` concurrency |
| `MemoryExtractorTest` | 15/15 | `0.102s` | English, Hinglish, Devanagari Hindi extraction, Unicode matra relevance ranking |
| `LocalCommandRouterTest` | 10/10 | `0.213s` | EN/HI/Hinglish routing, multi-app chaining, Docs/Files/Speed/Annotations/Minimize |
| `SafetyGuardianTest` | 9/9 | `0.075s` | `BLOCKED` secrets/payments/traversal/Hindi rules, `ALWAYS_HIGH` delete/SMS/email gates, `AutonomyMode` matrix |
| `DocumentStudioTest` | 8/8 | `0.063s` | Real OOXML `.docx`/`.xlsx`/`.pptx` ZIP & XML validation, Devanagari UTF-8, `.csv`/`.html`/`.md`, DuckDuckGo parser |
| `CodeStudioTest` | 8/8 | `0.079s` | `HtmlPreviewBundler` CSS/JS inlining, console bridge, all 6 starter templates |
| `EndToEndAgentTest` | 5/5 | `5.603s` | Real `AgentOrchestrator` + `ToolRegistry` + `SafetyGuardian` + `LocalCommandRouter` + `OoxmlBuilder` + `FileManagerPathGuard` (pause/resume/correction, delete approval, Hindi/Hinglish, Office docs, payment blocks) |
| `FileManagerTest` | 5/5 | `0.013s` | Traversal/absolute/null-byte/drive-prefix/sibling-prefix/symlink escape guards |
| `AgentOrchestratorTest` | 4/4 | `0.856s` | Pause/resume gating, mid-task `injectCorrection()`, stuck-loop recovery |
| `ToolRegistryTest` | 4/4 | `1.065s` | All **68** unique tools registered, schema validity, file/doc/speed/style/cursor dispatch |

## Lint & Release Verification
- `lintDebug`: **`0` errors**, **`70` warnings** (`GradleDependency`: 39, `UnusedResources`: 8, `DrawAllocation`: 4, `SetTextI18n`: 4, `AndroidGradlePluginVersion`: 3, `ObsoleteSdkInt`: 3, `DefaultLocale`: 2, `InlinedApi`: 2, `ModifierParameter`: 2, `MonochromeLauncherIcon`: 2, `SdCardPath`: 1).
- `lintVitalRelease` + `minifyReleaseWithR8` + `shrinkReleaseRes`: **PASS** (`app-release-unsigned.apk`: `1,861,728` bytes).
- `assembleDebug`: **PASS** (`app-debug.apk`: `18,998,425` bytes).

## Categories `NOT VERIFIED` (No Device / Emulator / `/dev/kvm` in This VM)
- Live Android runtime permission dialogs (`RECORD_AUDIO`, `POST_NOTIFICATIONS`, `SYSTEM_ALERT_WINDOW`, `BIND_ACCESSIBILITY_SERVICE`, `MediaProjection`)
- Real `SpeechRecognizer` / `TextToSpeech` audio hardware (EN/HI/Hinglish pronunciation & background noise)
- Live Accessibility taps/swipes/typing across third-party apps (Chrome, YouTube, Gmail, WhatsApp, Play Store)
- Live `FloatingAssistantService` rendering, drag/edge-snap, minimize pill, and `AnnotationOverlayManager` pixel alignment
- Live cellular/Wi-Fi switching, battery drain, RAM profiling, and real cloud LLM API responses (no user API keys stored in VM)
- Signed release APK installation & Play Store compatibility checks
