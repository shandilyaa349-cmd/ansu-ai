# Security Audit — Ansu AI (`v0.4.0-alpha`)

## Security Controls Verified (`FIXED AND VERIFIED`)

1. **Encrypted Credential Vault (`SettingsStore.kt`):**
   - API keys are encrypted per-provider using Android Keystore AES-256-GCM (`enc:v1:`).
   - Refuses plaintext fallback on Keystore failure; tracks `pendingEncryptProviders` and `legacyDecryptFailed` so transient Keystore errors never silently clear `isEncryptionDegraded` or delete stored ciphertext/legacy keys.
   - Strict per-provider isolation for `apiKey`, `model`, and `baseUrl` prevents accidental cross-provider leakage (including `OLLAMA` cleartext loopback URLs leaking into `GEMINI`).

2. **Network Security & Header Auth (`network_security_config.xml`, `LlmClients.kt`):**
   - TLS enforced by default globally; cleartext HTTP permitted strictly on `localhost` and `127.0.0.1` for local Ollama servers.
   - Gemini API key moved from `?key=` query string to the `x-goog-api-key` HTTP header.
   - Unused `okhttp-logging` removed; zero API-key logging anywhere in `app/src/main/java`.

3. **Secret Redaction & Log Privacy (`SensitiveDataRedactor.kt`, `AgentOrchestrator.kt`):**
   - Linear O(n)/O(1)-stack scanners eliminate `StackOverflowError` DoS crashes on large/malicious screen trees or JSON payloads.
   - Preserves valid JSON syntax on flat and escaped/nested JSON strings.
   - Masks ASCII/Devanagari/Arabic-Indic digits, Luhn-valid payment cards, ZWSP/ZWJ-obfuscated cards/passwords/CVVs, API keys, JWTs, Bearer tokens, single/double-quoted secrets, and unquoted `api_key`/`token`/`password` assignments.
   - `AgentOrchestrator.logAudit()` now sanitizes both `argsJson` and `outputSummary` via `SensitiveDataRedactor.redactForLog()` before Room insertion.

4. **Explicit Screen-Upload Privacy Consent (`Models.kt`, `AgentOrchestrator.kt`, `SettingsScreen.kt`):**
   - `allowRemoteScreenUpload` defaults to **`false`**. Cloud vision models receive screenshots only after explicit opt-in **and** only when `modelSupportsVision()` returns `true` (excluding `realtime`, `audio`, `embedding`, `claude-1`/`claude-2`, and text-only models).

5. **Cloud Backup & Device Transfer Exclusions (`backup_rules.xml`, `data_extraction_rules.xml`):**
   - Excludes `ansu_settings.xml`, `ansu_ai.db` (+ `-wal`/`-shm`), `ansu_workspace`, and `ansu_studio` from both `<cloud-backup>` and `<device-transfer>`.

6. **Path Traversal Protection & File Safety (`FileManagerPathGuard.kt`, `SafetyGuardian.kt`):**
   - Rejects null bytes, leading `/`/`\`, Windows drive prefixes, `..` traversal, sibling-prefix tricks, and symlink escapes outside `canonicalFile`.
   - `file_delete`, `doc_delete`, `studio_delete_file`, `compose_sms`, `compose_email`, and `run_termux_command` remain `ALWAYS_HIGH` (mandatory human approval in all `AutonomyMode`s).
   - Payments, UPI PINs, OTPs, CVVs, passwords, and factory reset are `BLOCKED` across English, Hinglish, and Devanagari Hindi.

## Residual Risks / Items to Address Before Public Release
- **No production release keystore configured** (release build produces `app-release-unsigned.apk`).
- **`QUERY_ALL_PACKAGES` & Accessibility Service** require Google Play policy declaration/review if published on Play Store (intended for personal/sideloaded APK or accessibility-documented distribution).
- **On-device Keystore hardware behavior** (`StrongBox`/TEE edge cases across OEM ROMs) is **`NOT VERIFIED`** without a physical Android phone.
