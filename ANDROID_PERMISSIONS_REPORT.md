# Android Permissions Report — Ansu AI (`v0.4.0-alpha`)

All permissions comply with Android's runtime and special-access security model. No permission dialog, `FLAG_SECURE`, lock screen, or sandbox restriction is ever bypassed.

| Permission / Capability | Manifest Declaration | Runtime / Special Flow | Purpose | Graceful Fallback When Denied |
|---|---|---|---|---|
| `INTERNET`, `ACCESS_NETWORK_STATE` | Yes | Normal (install-time) | Cloud LLM APIs (optional), Browser, DuckDuckGo research | Local Offline router works fully without network |
| `RECORD_AUDIO` | Yes | Runtime prompt (`MainActivity`) | `SpeechRecognizer` voice commands (EN/HI/Hinglish) | Text input & quick chips remain fully usable |
| `POST_NOTIFICATIONS` | Yes | Runtime prompt (API 33+) | Persistent foreground notification w/ Pause/Stop | Core in-app Assistant continues working |
| `SYSTEM_ALERT_WINDOW` | Yes | `ACTION_MANAGE_OVERLAY_PERMISSION` | Floating animated AI character & Skydive annotations | Full 6-tab in-app UI continues working |
| `BIND_ACCESSIBILITY_SERVICE` | Service permission | `ACTION_ACCESSIBILITY_SETTINGS` | Live UI tree reading (redacted), gestures, global actions | Intents (open app, alarm, URL, browser, docs, studio) still work |
| `FOREGROUND_SERVICE` + `SPECIAL_USE` + `MICROPHONE` | Yes | Android 14+ FGS type check | Keeps floating companion alive; adds `MICROPHONE` only when `RECORD_AUDIO` is granted | Falls back to `SPECIAL_USE` on `SecurityException` |
| `FOREGROUND_SERVICE_MEDIA_PROJECTION` | Yes | System consent dialog (`createScreenCaptureIntent()`) | Continuous in-memory live frames (`ScreenCaptureService`) | Falls back to API 30+ Accessibility `takeScreenshot()` |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | Yes | Optional system dialog | Reduces background kills of floating overlay | Service still runs while active |
| `CAMERA` | Yes (`required="false"`) | Optional | Flashlight (`CameraManager.setTorchMode`) | Clean error message if absent/denied |
| `CALL_PHONE` | Yes (`required="false"`) | Optional | Direct call only after `HIGH` approval | Defaults safely to `ACTION_DIAL` dialer |
| `QUERY_ALL_PACKAGES` + `<queries>` | Yes | Install-time (Play declaration needed for store) | Fuzzy launching installed apps by EN/HI name | System intents still work |
| `FileProvider` | Provider (`exported="false"`) | Internal URI grant | Sharing exported ZIPs / Office docs | Workspace files stay app-private |

**Testing Status:** Manifest, FGS type order (`startForeground` before `getMediaProjection`, `Callback` before `createVirtualDisplay`), and `lintDebug` checks passed (**0 errors**). Live interactive permission dialogs on a physical Android device remain **`NOT VERIFIED`** in this headless VM.
