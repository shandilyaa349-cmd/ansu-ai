# Ansu AI

**Ansu AI** is a standalone Android Skydive-style voice and screen AI agent. It runs directly on your phone — no desktop or laptop companion required — works over mobile data or Wi-Fi, supports **English, Hindi (`hi-IN`), and Hinglish**, and is built on a free, open-source stack.

Out of the box, Ansu AI runs immediately with its zero-key **Offline Assistant** router. You can optionally connect a free-tier cloud LLM (Google Gemini, Groq, OpenRouter free models), a local/LAN **Ollama** server, or any custom **OpenAI-compatible** endpoint in Settings.

> **Platform:** Android 8.0+ (`minSdk 26`), compiled and targeted for Android 15 (`compileSdk 35` / `targetSdk 35`), Kotlin `2.0.21`, Jetpack Compose (Material 3).

---

## Features

| Feature | What It Does |
| --- | --- |
| **Real-time Voice, Barge-In & Multilingual (EN/HI/Hinglish)** | On-device `SpeechRecognizer` with partial transcripts, smoothed audio level meter, sentence-chunked `TextToSpeech`, optional auto-listen with backoff (paused-safe via `setPaused`), instant barge-in, and **`AssistantLanguage`** support (`AUTO_HINGLISH`, `ENGLISH_IN`, `HINDI_IN`, `ENGLISH_US`) with automatic per-chunk Devanagari (`\u0900..\u097F`) TTS locale switching and one-shot locale fallback. |
| **Screen Vision, Live Watch & Control** | Real Android 14+ **`MediaProjection` `ScreenCaptureService`** streams strictly **in-memory** JPEG frames (≤720px, quality 60, never saved to disk) for continuous live screen observation, with API 30+ Accessibility `takeScreenshot()` fallback. `AnsuAccessibilityService` inspects up to 150 meaningful nodes, scales gestures by Action Speed (`0.5×–2.0×`), detects **manual user takeover**, and passes all nodes through `SensitiveDataRedactor`. |
| **Expressive AI Companion, Edge-Dock Minimize & Virtual Cursor** | One-tap **Open Assistant** launches an expressive animated AI companion character (`FloatingOrbView` / `AssistantOrb`) with natural blinking eyes across all 8 states (`IDLE`, `LISTENING`, `THINKING`, `SPEAKING`, `ACTING`, `PAUSED`, `AWAITING_APPROVAL`, `ERROR`). Double-tap (or tap `Min`) **minimizes** to a glowing `16dp × 60dp` edge-docked handle pill; single-tap expands. Includes Pause/Resume, **Take Over**, and Stop controls, floating approval cards, an animated **virtual AI cursor** (`CURSOR`), and customizable annotation colors. |
| **Built-in Agent Browser & Web Research** | `AgentBrowserEngine` wraps an attachable `WebView` with URL normalization, DuckDuckGo search fallback, DOM indexing (`data-ansu-idx`), click/fill/scroll/JS evaluation, console buffer, and headless OkHttp fallback — plus zero-key **`researchWeb()`** multi-source DuckDuckGo HTML research (`web_research` tool and Browser **Research** tab). |
| **Code Studio & Sandboxed File Manager** | `CodeStudioEngine` manages multi-file projects (`filesDir/ansu_studio/`) with **6 offline-ready templates** (`web_app`, `todo_app`, `calculator`, `canvas_game`, `python_cli`, `android_compose`), live `WebView` preview with JS console bridge, ZIP export (`FileProvider`), and Termux handoff. `FileManagerEngine` provides a sandboxed workspace (`filesDir/ansu_workspace/`) protected by `FileManagerPathGuard` traversal guards and `MediaStore` export to `Downloads/AnsuAI`. |
| **Office Document Studio (`.docx` / `.xlsx` / `.pptx` / `.pdf`)** | Pure-Kotlin `OoxmlBuilder` + `DocumentStudioEngine` create real **Word (`.docx`)**, **Excel (`.xlsx`)**, **PowerPoint (`.pptx`)**, **CSV (`.csv`)**, **HTML (`.html`)**, **Markdown (`.md`)**, **TXT (`.txt`)**, and multi-page A4 native **`PdfDocument` (`.pdf`)** files directly on-device with full UTF-8 / Devanagari support, `Downloads/AnsuAI` export, and `FileProvider` sharing — zero external JARs or paid APIs. |
| **Persistent AI Memory, Audit Log & Macros** | Local Room SQLite database (`ansu_ai.db`) storing chat history (`chat_messages`), categorized and pinned memories (`memories`) with English/Hindi/Hinglish heuristic auto-extraction (`MemoryExtractor`) and Unicode-safe relevance ranking, tool execution audit trails (`audit_logs`), and reusable workflow macros (`workflow_macros`). |
| **Multi-Agent Orchestrator & Safety Guardian** | `AgentOrchestrator` coordinates **67 typed JSON-Schema tools** across 8 specialist roles (`SCREEN`, `PHONE`, `BROWSER`, `CODER`, `FILES`, `DOCS`, `MEMORY`, `ORCHESTRATOR`). Supports structured **Observe → Plan → Execute → Verify** steps, **Pause / Resume / Interrupt**, **live mid-task correction (`injectCorrection`)**, **Manual Takeover auto-pause**, **continuous live screen watch**, **stuck-loop error recovery**, adjustable **Action Speed (`0.5×–2.0×`)**, and multi-app workflow chaining. |
| **Free-Tier & Offline AI Providers** | Supports zero-key `LOCAL_OFFLINE` (`LocalCommandRouter`, English/Hindi/Hinglish), **Google Gemini** (`gemini-2.0-flash`), **Groq** (`llama-3.3-70b-versatile`), **OpenRouter** (`google/gemini-2.0-flash-exp:free`), **Ollama** local/LAN (`llama3.2`, no key required), and custom **OpenAI-compatible** endpoints. |

---

## Verification Status

- **Build, Lint & Tests (VM / CI):** `gradle -p . --no-daemon testDebugUnitTest assembleDebug lintDebug` — **`BUILD SUCCESSFUL`**
  - **Kotlin warnings:** **0** (`:app:compileDebugKotlin` and `:app:compileDebugUnitTestKotlin`)
  - **Android Lint:** **0 errors**, 70 non-blocking warnings
  - **Unit & E2E tests:** **75 / 75 passed** across **10 suites** (`SensitiveDataRedactorTest` 7, `EndToEndAgentTest` 5, `LocalCommandRouterTest` 10, `AgentOrchestratorTest` 4, `SafetyGuardianTest` 9, `ToolRegistryTest` 4, `MemoryExtractorTest` 15, `DocumentStudioTest` 8, `FileManagerTest` 5, `CodeStudioTest` 8)
  - **Debug APK:** `app/build/outputs/apk/debug/app-debug.apk` (**18,751,521 bytes**)
- **On-Device Runtime Verification:** Live testing on a physical Android phone — system permission flows, `MediaProjection` capture dialogs, Accessibility gestures across third-party apps, floating overlay minimize/expand, and live STT/TTS voice loops — is pending because this VM has no connected device, emulator, or `/dev/kvm`.

See [docs/FEATURE_AUDIT.md](docs/FEATURE_AUDIT.md) for the full, strictly honest Skydive comparison matrix (`WORKING` / `FIXED` / `PARTIAL` / `MISSING` / `BLOCKED`).

---

## Quick Start

### Prerequisites

- **Gradle `8.8+`** (the project uses `agp = "8.6.1"`, `kotlin = "2.0.21"`, and JVM target `17`; no Gradle wrapper is committed in this repository, so invoke `gradle` directly).
- **Android SDK** with Platform `35` and Build Tools configured in `local.properties` (`sdk.dir=/path/to/android-sdk`).
- **ADB** for installing on a device or emulator running Android 8.0 (`API 26`) or higher.

### 1. Build, Test & Lint

```bash
gradle -p . --no-daemon testDebugUnitTest assembleDebug lintDebug
```

The debug APK is generated at `app/build/outputs/apk/debug/app-debug.apk`. You can also run builds (`assembleDebug`) or the 75 JVM tests (`testDebugUnitTest`) individually.

### 2. Install via ADB

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### 3. Grant Permissions in the Setup Tab

Open **Ansu AI** and go to the **Setup** tab to grant permissions as needed (each feature degrades gracefully if its optional permission is skipped):

- **Accessibility Service** (*Ansu AI Screen Assistant*) — required for reading screen content, gestures, manual takeover detection, and on-screen automation.
- **Display Over Other Apps** (`SYSTEM_ALERT_WINDOW`) — required for **Open Assistant (Floating Character)**, edge-dock minimize handle, command bar, approval cards, virtual cursor, and screen annotations.
- **Live Screen Vision (`MediaProjection`)** — optional, tap **Start Live Vision** in Setup to stream in-memory frames directly to vision models without Accessibility screenshot rate limits.
- **Microphone** (`RECORD_AUDIO`) — required for voice input and barge-in.
- **Notifications** (`POST_NOTIFICATIONS`) — recommended on Android 13+ for foreground service Pause/Resume & Stop controls and task status.
- **Ignore Battery Optimizations** — optional, helps keep the floating assistant alive in the background.
- **Optional device controls:** `CAMERA` (flashlight), `CALL_PHONE` (direct calls; defaults to safe `ACTION_DIAL` otherwise).

### 4. Choose a Free AI Provider, Language & Controls

- **Offline Assistant (default when no key is saved):** Works immediately with zero API key in **English, Hindi, and Hinglish** for launching apps, alarms/timers, flashlight, battery/device status, screen actions, DuckDuckGo web research, Office document creation (`.docx`/`.xlsx`/`.pptx`/`.pdf`), Code Studio projects, sandboxed file commands, annotation color & speed controls, multi-app workflow chains, memory commands, and floating companion minimize/expand.
- **Cloud / LAN LLM (Settings tab):** Pick **Google Gemini**, **Groq**, **OpenRouter**, **Ollama (Local/LAN)**, or **OpenAI-Compatible**, enter your API key (not required for Ollama) and optional base URL/model override, and tap **Test Connection**.
- **Voice, Safety & Visual Tuning (Settings tab):** Configure **Language (EN / HI / Hinglish)**, **Action Speed** (`0.5×–2.0×`), **Continuous Screen Watch** (`500–3000 ms`), **Manual Takeover Auto-Pause**, and **Annotation Appearance** color presets.

See [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) for the full architecture diagram, module breakdown, orchestration loop, safety matrix, and optional external relay integration notes.

---

## Safety & Privacy

Ansu AI is designed with local-first privacy and layered safety checks:

- **In-Memory Live Vision:** Frames captured by `ScreenCaptureService` (`MediaProjection`) stay strictly in memory as a single rolling JPEG buffer and are never written to disk.
- **Sensitive Data Redaction (`SensitiveDataRedactor`):** Before screen snapshots leave the accessibility service, password fields are masked as `[REDACTED_PASSWORD]`, 13–19 digit card numbers as `[REDACTED_CARD]`, and OTP/PIN/CVV/UPI/secret values (including those inferred from nearby labels or resource IDs) as `[REDACTED]`, flagging affected nodes with `isSensitive = true`.
- **Sandboxed Workspace (`FileManagerPathGuard`):** All file-agent and document-studio operations are confined to `filesDir/ansu_workspace/`, rejecting `..` traversal, absolute paths, null bytes, Windows drive prefixes, sibling-prefix tricks, and symlink escapes.
- **Human-in-the-Loop Approval Matrix (`SafetyGuardian`):**
  - `BLOCKED` actions (factory reset, device wipe, destructive shell commands like `rm -rf`/`mkfs`/`dd if=`, typing passwords/OTPs/CVVs/card numbers, payment confirmations/UPI PINs in **English, Hindi, and Hinglish**, uninstalling security apps, and file path traversal/system paths) are **always refused** in every mode.
  - `HIGH` risk actions (direct calls, SMS/email drafting, shell/Termux commands, **`file_delete`**, **`doc_delete`**, **`studio_delete_file`**, Hindi/Hinglish delete verbs like `hatao`/`mita do`/`हटाओ`, UI actions matching high-stakes verbs like *send*, *submit*, *pay now*, *checkout*, *uninstall*, or interacting with financial apps) **always require explicit user approval** via in-app or floating approval cards.
  - `MEDIUM` and `LOW` actions honor the selected autonomy mode: `ASK_ALWAYS`, `BALANCED` (default), or `AUTONOMOUS_SAFE`.
  - See the full matrix in [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md#safety-guardian-risk-matrix).
- **Local-Only Room Database:** Chat history, memories, audit logs, and workflow macros are stored strictly on-device in SQLite (`ansu_ai.db`). Ansu AI has no analytics SDK or telemetry backend of its own.
- **API Key & Backup Protections:** API keys and provider settings live in a dedicated `SharedPreferences` file (`ansu_settings.xml`), which is explicitly excluded from both cloud backups and device-to-device transfers in [`backup_rules.xml`](app/src/main/res/xml/backup_rules.xml) and [`data_extraction_rules.xml`](app/src/main/res/xml/data_extraction_rules.xml). The OkHttp LLM client deliberately omits HTTP header/body logging interceptors and sanitizes API keys and `Bearer` tokens from error messages.
- **Android Build Note:** `usesCleartextTraffic="true"` is enabled in [`AndroidManifest.xml`](app/src/main/AndroidManifest.xml) specifically to allow connections to local/LAN Ollama or self-hosted OpenAI-compatible servers.

---

## License & Open-Source Stack

No standalone `LICENSE` file is currently committed in this repository; add your preferred open-source license before distributing binaries.

Key dependencies declared in [`gradle/libs.versions.toml`](gradle/libs.versions.toml):

| Library / Tool | Version | Purpose |
| --- | --- | --- |
| Android Gradle Plugin (`agp`) | `8.6.1` | Build system (runs on Gradle `8.8`, supports SDK `35`) |
| Kotlin / KSP | `2.0.21` / `2.0.21-1.0.28` | Language, Compose compiler, Room code generation |
| Jetpack Compose BOM | `2024.11.00` | Material 3 UI, icons, graphics, tooling |
| AndroidX Core KTX / Lifecycle / Activity Compose | `1.15.0` / `2.8.7` / `1.9.3` | Android platform helpers, lifecycle-aware state, Compose host |
| Navigation Compose | `2.8.4` | Tab navigation (`ASSISTANT`, `BROWSER`, `STUDIO`, `MEMORY`, `SETUP`, `SETTINGS`) |
| Room (`runtime`, `ktx`, `compiler`) | `2.6.1` | Local SQLite persistence (`room.generateKotlin=true`) |
| OkHttp | `4.12.0` | HTTP client for LLM APIs, headless browser fetch & DuckDuckGo research |
| `kotlinx-serialization-json` | `1.7.3` | Pure-Kotlin JSON models, tool schemas, API payloads |
| `kotlinx-coroutines` | `1.9.0` | Structured concurrency, cancellation, flows |
| JUnit / MockK / Espresso | `4.13.2` / `1.13.13` / `3.6.1` | Unit, end-to-end JVM, and instrumentation testing |

Dependency resolution in [`settings.gradle.kts`](settings.gradle.kts) includes Google's Maven Central mirror (`https://maven-central.storage-download.googleapis.com/maven2/`) before `mavenCentral()` to avoid upstream rate limits.
