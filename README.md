# Ansu AI

**Ansu AI** is a standalone Android Skydive-style voice and screen AI agent. It runs directly on your phone — no desktop or laptop companion required — works over mobile data or Wi-Fi, and is built on a free, open-source stack.

Out of the box, Ansu AI runs immediately with its zero-key **Offline Assistant** router. You can optionally connect a free-tier cloud LLM (Google Gemini, Groq, OpenRouter free models), a local/LAN **Ollama** server, or any custom **OpenAI-compatible** endpoint in Settings.

> **Platform:** Android 8.0+ (`minSdk 26`), compiled and targeted for Android 15 (`compileSdk 35` / `targetSdk 35`), Kotlin `2.0.21`, Jetpack Compose (Material 3).

---

## Features

| Feature | What It Does |
| --- | --- |
| **Real-time Voice & Barge-In** | On-device `SpeechRecognizer` with partial transcripts, smoothed audio level meter, sentence-chunked `TextToSpeech` playback, optional auto-listen with backoff, and instant barge-in (speaking or tapping cancels prior TTS and in-flight tasks). |
| **Screen Vision & Control** | `AnsuAccessibilityService` inspects the live UI tree (up to 150 meaningful nodes with `labeledBy`/`hintText` context), captures API 30+ screenshots scaled to ≤720px JPEG for vision models, and performs taps, long-presses, swipes, scrolls, text entry, and global navigation actions — all after passing through `SensitiveDataRedactor`. |
| **Skydive-Style Floating Orb & Annotations** | `FloatingAssistantService` renders a draggable animated canvas orb over other apps with voice-reactive equalizer rings, edge snap, single-tap voice toggle, double-tap stop, long-press quick command bar, auto-flipped subtitle pill, floating approval cards, and animated non-touchable screen annotations (`CIRCLE`, `RECT`, `ARROW`, `LABEL`, `RIPPLE`). |
| **Built-in Agent Web Browser** | `AgentBrowserEngine` wraps an attachable `WebView` with URL normalization, DuckDuckGo search fallback, DOM element indexing (`data-ansu-idx`), visible text extraction, click/fill/scroll/JS evaluation, screenshot capture, console log buffer, and an OkHttp headless text-fetch fallback when no `WebView` is attached. |
| **On-Device Code & App Builder Studio** | `CodeStudioEngine` manages multi-file projects stored locally in app files (`filesDir/ansu_studio/`), ships with **6 offline-ready templates** (`web_app`, `todo_app`, `calculator`, `canvas_game`, `python_cli`, `android_compose`), bundles local HTML/CSS/JS into a live sandboxed `WebView` preview with a JS console bridge, and supports **ZIP export** (`FileProvider`) and **Termux** handoff intents. |
| **Persistent AI Memory, Audit Log & Macros** | Local Room SQLite database (`ansu_ai.db`) storing chat history (`chat_messages`), categorized and pinned memories (`memories`) with heuristic auto-extraction (`MemoryExtractor`) and offline lexical/recency relevance ranking, tool execution audit trails (`audit_logs`), and reusable workflow macros (`workflow_macros`). |
| **Multi-Agent Orchestrator & Safety Guardian** | `AgentOrchestrator` coordinates **52 typed JSON-Schema tools** across specialist roles (`SCREEN`, `PHONE`, `BROWSER`, `CODER`, `MEMORY`, `ORCHESTRATOR`, `SAFETY`). Every tool call passes through `SafetyGuardian` before execution and is recorded in the audit log. |
| **Free-Tier & Offline AI Providers** | Supports zero-key `LOCAL_OFFLINE` (`LocalCommandRouter`), **Google Gemini** (`gemini-2.0-flash`), **Groq** (`llama-3.3-70b-versatile`), **OpenRouter** (`google/gemini-2.0-flash-exp:free`), **Ollama** local/LAN (`llama3.2`, no key required), and custom **OpenAI-compatible** endpoints. |

---

## Quick Start

### Prerequisites

- **Gradle `8.8+`** (the project uses `agp = "8.6.1"`, `kotlin = "2.0.21"`, and JVM target `17`; no Gradle wrapper is committed in this repository, so invoke `gradle` directly).
- **Android SDK** with Platform `35` and Build Tools configured in `local.properties` (`sdk.dir=/path/to/android-sdk`).
- **ADB** for installing on a device or emulator running Android 8.0 (`API 26`) or higher.

### 1. Build the Debug APK

```bash
gradle -p . --no-daemon assembleDebug
```

The debug APK is generated at `app/build/outputs/apk/debug/app-debug.apk`.

### 2. Run Unit Tests

Pure JVM JUnit 4 unit tests cover sensitive-data redaction, memory extraction/ranking, safety policies, offline command routing, tool registration, and Code Studio template bundling:

```bash
gradle -p . --no-daemon testDebugUnitTest
```

### 3. Install via ADB

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### 4. Grant Permissions in the Setup Tab

Open **Ansu AI** and go to the **Setup** tab to grant permissions as needed (each feature degrades gracefully if its optional permission is skipped):

- **Accessibility Service** (*Ansu AI Screen Assistant*) — required for reading screen content, gestures, and on-screen automation.
- **Display Over Other Apps** (`SYSTEM_ALERT_WINDOW`) — required for the floating orb, command bar, approval cards, and screen annotations.
- **Microphone** (`RECORD_AUDIO`) — required for voice input and barge-in.
- **Notifications** (`POST_NOTIFICATIONS`) — recommended on Android 13+ for foreground service controls and task status.
- **Ignore Battery Optimizations** — optional, helps keep the floating assistant alive in the background.
- **Optional device controls:** `CAMERA` (flashlight), `CALL_PHONE` (direct calls; defaults to safe `ACTION_DIAL` otherwise).

### 5. Choose a Free AI Provider (or Stay Offline)

- **Offline Assistant (default when no key is saved):** Works immediately with zero API key for launching apps, alarms/timers, flashlight, battery/device status, screen actions, browser searches, Code Studio project creation, memory commands, and floating orb toggles.
- **Cloud / LAN LLM (Settings tab):** Pick **Google Gemini**, **Groq**, **OpenRouter**, **Ollama (Local/LAN)**, or **OpenAI-Compatible**, enter your API key (not required for Ollama) and optional base URL/model override, and tap **Test Connection**.

See [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) for the full architecture diagram, module breakdown, orchestration loop, safety matrix, and optional external relay integration notes.

---

## Safety & Privacy

Ansu AI is designed with local-first privacy and layered safety checks:

- **Sensitive Data Redaction (`SensitiveDataRedactor`):** Before screen snapshots leave the accessibility service, password fields are masked as `[REDACTED_PASSWORD]`, 13–19 digit card numbers as `[REDACTED_CARD]`, and OTP/PIN/CVV/UPI/secret values (including those inferred from nearby labels or resource IDs) as `[REDACTED]`, flagging affected nodes with `isSensitive = true`.
- **Human-in-the-Loop Approval Matrix (`SafetyGuardian`):**
  - `BLOCKED` actions (factory reset, device wipe, destructive shell commands like `rm -rf`/`mkfs`/`dd if=`, typing passwords/OTPs/CVVs/card numbers, payment confirmation, uninstalling security apps) are **always refused** in every mode.
  - `HIGH` risk actions (direct calls, SMS/email drafting, shell/Termux commands, UI actions matching high-stakes verbs like *send*, *submit*, *pay now*, *checkout*, *uninstall*, or interacting with financial apps) **always require explicit user approval** via in-app or floating approval cards.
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
| OkHttp | `4.12.0` | HTTP client for LLM APIs and headless browser fetch |
| `kotlinx-serialization-json` | `1.7.3` | Pure-Kotlin JSON models, tool schemas, API payloads |
| `kotlinx-coroutines` | `1.9.0` | Structured concurrency, cancellation, flows |
| JUnit / MockK / Espresso | `4.13.2` / `1.13.13` / `3.6.1` | Unit and instrumentation testing |

Dependency resolution in [`settings.gradle.kts`](settings.gradle.kts) includes Google's Maven Central mirror (`https://maven-central.storage-download.googleapis.com/maven2/`) before `mavenCentral()` to avoid upstream rate limits.
