# Real-Device Test Report — Ansu AI (`v0.6.0-alpha`, `versionCode = 7`)

## Environment Limitations (Checked Directly)
Executed on Ubuntu 24.04 VM (`2026-12-26`):
- `adb` binary: `/opt/android-sdk/platform-tools/adb` → **`List of devices attached` is EMPTY**
- Android `emulator`: **Not installed**
- `/dev/kvm`: **Not present** (`No such file or directory`)
- `maestro` / `appium`: **Not installed**
- `ANSU_KEYSTORE_*` / `ANSU_KEY_*`: **Not set** (unsigned release APK only)
- `NVIDIA_API_KEY`: **Not set** (unauthenticated VM probe to `https://integrate.api.nvidia.com/v1/models` returned `HTTP 200`, and `POST /v1/chat/completions` returned plain-text `HTTP 401 "Unauthorized access"`)

> **Honesty Rule:** Because no physical Android device or emulator is attached, **zero on-device runtime tests have been executed**. Every item below is honestly marked `NOT VERIFIED` or `BLOCKED` rather than inferred from compilation or JVM unit tests.

---

## Real-Device Test Matrix

| # | Test Scenario | Status | Verification Evidence / Blocker |
|---|---|---|---|
| 1 | Install `ansu-ai-v0.6.0-alpha-debug.apk` & cold launch | `NOT VERIFIED` | APK built (`18,703,321` B); no device attached |
| 2 | Install signed release APK | `BLOCKED` | No release signing keystore (`ANSU_KEYSTORE_*`) in VM; unsigned R8 APK built (`1,894,496` B) |
| 3 | Permission setup wizard (Mic, Overlay, Accessibility, MediaProjection, Notifications) | `NOT VERIFIED` | Needs physical device OS dialogs |
| 4 | Permission denial & recovery (deny Mic / Overlay / Accessibility) | `NOT VERIFIED` | Code emits `AssistantState.ERROR` + redirects to Setup; needs phone test |
| 5 | Floating animated AI character (`FloatingOrbView`), drag, minimize, expand | `NOT VERIFIED` | Needs physical screen & touch input |
| 6 | Live cursor (`CURSOR` + `RIPPLE`) during Accessibility actions | `NOT VERIFIED` | `emitCursorFeedback()` wired; needs phone test |
| 7 | Pause, Resume, Stop & Manual Takeover clearing stale annotations | `PASS` (JVM) / `NOT VERIFIED` (device) | Verified via `CoreReliabilityTest`; touch takeover needs phone |
| 8 | Voice STT in English, Hindi, and Hinglish (partial transcripts, EN/HI mix) | `NOT VERIFIED` | Requires real microphone + Google/OEM Speech Services |
| 9 | Voice barge-in during TTS (`120 ms` echo guard) & `AudioFocus` ducking/loss | `NOT VERIFIED` | Requires speaker/mic acoustics + incoming media/call |
| 10 | Voice offline fallback (`EXTRA_PREFER_OFFLINE`) on Airplane Mode / network drop | `NOT VERIFIED` | Needs physical device offline toggle & downloaded speech pack |
| 11 | Voice error recovery (`ERROR_AUDIO`, `ERROR_RECOGNIZER_BUSY`, `ERROR_CLIENT`) | `NOT VERIFIED` | Needs physical device fault testing |
| 12 | Open Chrome + foreground verification (`launchAndVerifyApp`) | `NOT VERIFIED` | Needs Chrome + Accessibility enabled on phone |
| 13 | Open YouTube + scroll down + go back + foreground verification | `NOT VERIFIED` | Needs YouTube + Accessibility enabled on phone |
| 14 | Open Settings + navigate sections | `NOT VERIFIED` | Needs physical device |
| 15 | File manager & `MediaStore` Downloads search (`"find my downloaded file"`) | `NOT VERIFIED` | Needs Android scoped storage + sample download file |
| 16 | `MediaProjection` screen capture + adaptive `540px/q55` vs `720px/q65` | `NOT VERIFIED` | Requires OS consent dialog + real framebuffer |
| 17 | Protected `FLAG_SECURE` window error surfacing (`lastScreenshotError`) | `NOT VERIFIED` | Test against banking/password screen on phone |
| 18 | Stale snapshot guard refusing blind tap after app switch | `PASS` (JVM) / `NOT VERIFIED` (device) | Verified in `CoreReliabilityTest`; real app-switch timing needs phone |
| 19 | Multi-app workflow (`"Open Chrome and then open YouTube"`) | `NOT VERIFIED` | Needs physical device launcher transitions |
| 20 | Live authenticated NVIDIA NIM (`thinkingmachines/inkling-2-mini`) chat & tool call | `BLOCKED` | No `NVIDIA_API_KEY` in VM (loopback SSE tests `PASS` in `NvidiaAndOpenAiCompatTest` & `CoreReliabilityTest`) |
| 21 | Network loss, HTTP 429 rate-limit `Retry-After`, & provider failover on cellular/Wi-Fi | `PASS` (JVM) / `NOT VERIFIED` (device) | Loopback verified; mobile data transition needs phone |
| 22 | Screen rotation (portrait ↔ landscape) while overlay & capture are active | `NOT VERIFIED` | Needs physical device rotation |
| 23 | Honest error state when fast-path / offline / stuck-loop fails | `PASS` (JVM) / `NOT VERIFIED` (device) | Verified in `CoreReliabilityTest` (never emits `Completed`) |
| 24 | Sustained RAM, CPU, battery, and 60 FPS overlay telemetry | `NOT VERIFIED` | Measure on phone via **PERF** strip + `adb shell dumpsys meminfo com.ansu.ai` |

---

## Manual Verification Checklist for Your Android Phone

After installing **`ansu-ai-v0.6.0-alpha-debug.apk`**:

1. **Setup & Permissions:** Open Ansu AI → tap **Open Assistant** → verify it prompts cleanly if Mic, Overlay, or Accessibility is missing → grant them and confirm the floating orb appears.
2. **Permission Denial Test:** Revoke Microphone in Android Settings → tap orb mic button → verify orb enters `ERROR` state with a clear message and routes to Setup (no crash or fake `Listening...`).
3. **App Opening & Verification:**
   - Say or type **`Open Chrome`** → verify Chrome opens and step log says `foreground verified` (with Accessibility on).
   - Say or type **`Open YouTube`**, then **`Scroll down`**, then **`Go back`**.
   - Say or type **`Open Settings`**.
   - Say or type **`Find my downloaded file`**.
4. **Honest Failure Check:** Type **`Open FakeAppXYZ`** → verify the app displays an **Error** state and never says `Done`/`Completed`.
5. **Voice EN / HI / Hinglish + Barge-in:**
   - Test `"Chrome kholo"`, `"YouTube open karo"`, `"pause"`, `"ruko"`, `"resume"`, `"chalu karo"`, `"stop"`.
   - Interrupt TTS mid-sentence by tapping the orb mic; confirm speech stops cleanly before listening begins.
   - Toggle Airplane Mode and confirm network error falls back or reports an honest error state instead of hanging.
6. **Screen Capture & Annotations:**
   - Start `MediaProjection` capture and verify live frames update.
   - Open an app with `FLAG_SECURE` (e.g., incognito/banking) and confirm screenshot refusal is reported honestly without bypassing security.
   - Trigger Pause / Take Over / Stop while an annotation/cursor is visible and confirm annotations clear immediately.
7. **Rotation & Recovery:** Rotate phone portrait ↔ landscape while overlay is active, switch between Chrome/YouTube/Settings, cancel a running task mid-step, and verify no crash or stuck overlay.
8. **Optional ADB Diagnostics (if connected to a PC):**
   ```bash
   adb install -r ansu-ai-v0.6.0-alpha-debug.apk
   adb shell dumpsys meminfo com.ansu.ai
   adb logcat -s AnsuAccessibility VoiceEngine FloatingAssistant ScreenCapture
   ```
   *(Optional UI automation: Maestro flows can target `com.ansu.ai` once connected to a real device or local emulator with KVM.)*
