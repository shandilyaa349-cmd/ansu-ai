package com.ansu.ai.phone

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.provider.AlarmClock
import android.provider.MediaStore
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.ansu.ai.core.model.PhoneExecutor
import com.ansu.ai.core.model.ToolExecutionResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Executes real Android phone actions (app launching, URLs, alarms/timers, calls,
 * SMS, email, flashlight, volume, clipboard, battery/device status, system settings, sharing, Termux).
 */
class PhoneToolsExecutor(
    private val context: Context,
    private val foregroundPackageVerifier: (suspend () -> String?)? = null
) : PhoneExecutor {

    private val packageManager: PackageManager get() = context.packageManager

    override suspend fun openApp(nameOrPackage: String): ToolExecutionResult {
        val raw = nameOrPackage.trim()
        if (raw.isEmpty()) {
            return failure("open_app", "App name or package name cannot be empty.")
        }

        // 1. Direct package name match
        val directIntent = packageManager.getLaunchIntentForPackage(raw)
        if (directIntent != null) {
            return launchAndVerifyApp(
                intent = directIntent,
                label = raw,
                expectedPackage = raw
            )
        }

        val normalized = raw.lowercase(Locale.ROOT)

        // 2. Check alias packages first
        val aliasPackages = APP_ALIASES[normalized].orEmpty()
        for (pkg in aliasPackages) {
            val intent = packageManager.getLaunchIntentForPackage(pkg)
            if (intent != null) {
                return launchAndVerifyApp(
                    intent = intent,
                    label = raw,
                    expectedPackage = pkg
                )
            }
        }

        // 3. Fuzzy match across installed launcher apps
        val installed = listInstalledApps()
        val matched = findBestAppMatch(normalized, installed)
        if (matched != null) {
            val (label, pkg) = matched
            val launchIntent = packageManager.getLaunchIntentForPackage(pkg)
            if (launchIntent != null) {
                return launchAndVerifyApp(
                    intent = launchIntent,
                    label = label,
                    expectedPackage = pkg
                )
            }
        }

        // 4. System intent fallbacks for common built-in apps
        val fallbackIntent = buildFallbackAppIntent(normalized)
        if (fallbackIntent != null) {
            return startActivitySafe(
                intent = fallbackIntent,
                toolName = "open_app",
                successMessage = "Launched $raw via system intent (foreground unverified)"
            )
        }

        return failure("open_app", "Could not find an installed app matching '$raw'.")
    }

    private suspend fun launchAndVerifyApp(
        intent: Intent,
        label: String,
        expectedPackage: String
    ): ToolExecutionResult {
        val launched = startActivitySafe(
            intent = intent,
            toolName = "open_app",
            successMessage = "Launched $label ($expectedPackage)",
            artifacts = mapOf("appLabel" to label, "packageName" to expectedPackage)
        )
        if (!launched.success) return launched

        val verifier = foregroundPackageVerifier
            ?: return launched.copy(
                output = "Launched $label ($expectedPackage) — foreground unverified (enable Accessibility to confirm).",
                artifacts = launched.artifacts + ("foregroundVerified" to "false")
            )

        var observedPkg: String? = null
        repeat(8) {
            kotlinx.coroutines.delay(100L)
            observedPkg = runCatching { verifier.invoke() }.getOrNull()
            if (observedPkg == expectedPackage) {
                return launched.copy(
                    output = "Opened $label ($expectedPackage) — foreground verified.",
                    artifacts = launched.artifacts + mapOf(
                        "foregroundVerified" to "true",
                        "foregroundPackage" to expectedPackage
                    )
                )
            }
        }

        val detail = if (!observedPkg.isNullOrBlank()) {
            "foreground is still '$observedPkg' (may still be loading or blocked by Android)"
        } else {
            "foreground unverified"
        }
        return launched.copy(
            output = "Launched $label ($expectedPackage) — $detail.",
            artifacts = launched.artifacts + mapOf(
                "foregroundVerified" to "false",
                "foregroundPackage" to observedPkg.orEmpty()
            )
        )
    }

    override suspend fun listInstalledApps(query: String?): List<Pair<String, String>> =
        withContext(Dispatchers.IO) {
            val mainIntent = Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            }
            val resolveInfos = try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    packageManager.queryIntentActivities(
                        mainIntent,
                        PackageManager.ResolveInfoFlags.of(0L)
                    )
                } else {
                    @Suppress("DEPRECATION")
                    packageManager.queryIntentActivities(mainIntent, 0)
                }
            } catch (_: Throwable) {
                emptyList()
            }

            val filter = query?.trim()?.lowercase(Locale.ROOT).orEmpty()
            resolveInfos
                .mapNotNull { info ->
                    val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
                    val label = info.loadLabel(packageManager)?.toString()?.trim().orEmpty()
                        .ifEmpty { pkg }
                    label to pkg
                }
                .distinctBy { (_, pkg) -> pkg }
                .filter { (label, pkg) ->
                    filter.isEmpty() ||
                        label.lowercase(Locale.ROOT).contains(filter) ||
                        pkg.lowercase(Locale.ROOT).contains(filter)
                }
                .sortedBy { (label, _) -> label.lowercase(Locale.ROOT) }
        }

    override suspend fun openUrl(url: String): ToolExecutionResult {
        val raw = url.trim()
        if (raw.isEmpty()) return failure("open_url", "URL cannot be empty.")

        val normalized = when {
            raw.startsWith("http://", ignoreCase = true) ||
                raw.startsWith("https://", ignoreCase = true) -> raw
            raw.contains("://") -> return failure("open_url", "Only http and https URLs are supported.")
            else -> "https://$raw"
        }

        val uri = try {
            Uri.parse(normalized)
        } catch (t: Throwable) {
            return failure("open_url", "Invalid URL '$normalized': ${t.message}")
        }

        val host = uri.host?.lowercase(Locale.ROOT).orEmpty()
        val isYouTubeHost = host == "youtube.com" ||
            host.endsWith(".youtube.com") ||
            host == "youtu.be"
        if (isYouTubeHost) {
            val ytIntent = Intent(Intent.ACTION_VIEW, uri).apply {
                setPackage("com.google.android.youtube")
            }
            val ytResult = startActivitySafe(
                intent = ytIntent,
                toolName = "open_url",
                successMessage = "Opened $normalized in YouTube",
                artifacts = mapOf("url" to normalized, "packageName" to "com.google.android.youtube")
            )
            if (ytResult.success) return ytResult
        }

        val intent = Intent(Intent.ACTION_VIEW, uri)
        return startActivitySafe(
            intent = intent,
            toolName = "open_url",
            successMessage = "Opened $normalized",
            artifacts = mapOf("url" to normalized)
        )
    }

    override suspend fun openSettings(section: String): ToolExecutionResult {
        val key = section.trim().lowercase(Locale.ROOT)
            .replace('-', '_')
            .replace(' ', '_')
        val pkgUri = Uri.parse("package:${context.packageName}")

        val intent = when (key) {
            "accessibility", "a11y" -> Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            "overlay", "draw_over_apps", "display_over_other_apps", "appear_on_top" ->
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkgUri)
            "app_details", "app_info", "app", "permissions" ->
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri)
            "wifi", "wi_fi", "internet", "network" ->
                Intent(Settings.ACTION_WIFI_SETTINGS)
            "bluetooth", "bt" ->
                Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
            "display", "screen", "brightness" ->
                Intent(Settings.ACTION_DISPLAY_SETTINGS)
            "battery_optimization", "battery_ignore", "ignore_battery", "unrestricted_battery" ->
                Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            "battery", "power" ->
                Intent(Intent.ACTION_POWER_USAGE_SUMMARY)
            "location", "gps" ->
                Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
            "sound", "volume", "audio" ->
                Intent(Settings.ACTION_SOUND_SETTINGS)
            "notifications", "notification" ->
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                    putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                }
            "security", "privacy" ->
                Intent(Settings.ACTION_SECURITY_SETTINGS)
            "date", "time" ->
                Intent(Settings.ACTION_DATE_SETTINGS)
            "developer", "dev_options" ->
                Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
            else -> Intent(Settings.ACTION_SETTINGS)
        }

        val result = startActivitySafe(
            intent = intent,
            toolName = "open_settings",
            successMessage = "Opened $key settings",
            artifacts = mapOf("section" to key)
        )
        return if (!result.success && intent.action != Settings.ACTION_SETTINGS) {
            startActivitySafe(
                intent = Intent(Settings.ACTION_SETTINGS),
                toolName = "open_settings",
                successMessage = "Opened system settings (fallback for '$key')"
            )
        } else {
            result
        }
    }

    override suspend fun placeCall(number: String, direct: Boolean): ToolExecutionResult {
        val sanitized = number.filter { it.isDigit() || it in "+*#,;" }
        if (sanitized.isEmpty()) {
            return failure("place_call", "Please provide a valid phone number.")
        }

        val hasCallPermission = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CALL_PHONE
        ) == PackageManager.PERMISSION_GRANTED

        val useDirectCall = direct && hasCallPermission
        val action = if (useDirectCall) Intent.ACTION_CALL else Intent.ACTION_DIAL
        val intent = Intent(action, Uri.parse("tel:${Uri.encode(sanitized)}"))

        val message = when {
            useDirectCall -> "Calling $sanitized"
            direct && !hasCallPermission -> "Opened dialer with $sanitized (CALL_PHONE permission not granted)"
            else -> "Opened dialer with $sanitized"
        }

        return startActivitySafe(
            intent = intent,
            toolName = "place_call",
            successMessage = message,
            artifacts = mapOf("number" to sanitized, "direct" to useDirectCall.toString())
        )
    }

    override suspend fun composeSms(recipient: String, body: String): ToolExecutionResult {
        val cleanRecipient = recipient.filter { it.isDigit() || it in "+*#,;" }
        val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:${Uri.encode(cleanRecipient)}")).apply {
            putExtra("sms_body", body)
        }
        return startActivitySafe(
            intent = intent,
            toolName = "compose_sms",
            successMessage = "Opened SMS composer for ${cleanRecipient.ifEmpty { "recipient" }}",
            artifacts = mapOf("recipient" to cleanRecipient)
        )
    }

    override suspend fun composeEmail(to: String, subject: String, body: String): ToolExecutionResult {
        val recipient = to.trim()
        val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:${Uri.encode(recipient)}")).apply {
            if (recipient.isNotEmpty()) putExtra(Intent.EXTRA_EMAIL, arrayOf(recipient))
            if (subject.isNotEmpty()) putExtra(Intent.EXTRA_SUBJECT, subject)
            if (body.isNotEmpty()) putExtra(Intent.EXTRA_TEXT, body)
        }
        return startActivitySafe(
            intent = intent,
            toolName = "compose_email",
            successMessage = "Opened email composer for ${recipient.ifEmpty { "recipient" }}",
            artifacts = mapOf("to" to recipient, "subject" to subject)
        )
    }

    override suspend fun setClipboard(text: String): ToolExecutionResult =
        withContext(Dispatchers.Main.immediate) {
            try {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    ?: return@withContext failure("set_clipboard", "Clipboard service is unavailable.")
                cm.setPrimaryClip(ClipData.newPlainText("Ansu AI", text))
                success(
                    toolName = "set_clipboard",
                    output = "Copied ${text.length} characters to clipboard."
                )
            } catch (t: Throwable) {
                failure("set_clipboard", "Failed to copy text to clipboard: ${t.message}")
            }
        }

    override suspend fun getClipboard(): ToolExecutionResult =
        withContext(Dispatchers.Main.immediate) {
            try {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    ?: return@withContext failure("get_clipboard", "Clipboard service is unavailable.")
                val clip = cm.primaryClip
                val text = if (clip != null && clip.itemCount > 0) {
                    clip.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                } else {
                    ""
                }
                success(
                    toolName = "get_clipboard",
                    output = if (text.isEmpty()) "Clipboard is empty." else text,
                    artifacts = mapOf("text" to text)
                )
            } catch (t: SecurityException) {
                failure("get_clipboard", "Clipboard read blocked by Android background restrictions.")
            } catch (t: Throwable) {
                failure("get_clipboard", "Failed to read clipboard: ${t.message}")
            }
        }

    override suspend fun toggleFlashlight(enabled: Boolean): ToolExecutionResult {
        val cm = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
            ?: return failure("toggle_flashlight", "Camera service is unavailable on this device.")

        return try {
            val cameraIds = cm.cameraIdList
            var chosenId: String? = null

            for (id in cameraIds) {
                val chars = cm.getCameraCharacteristics(id)
                val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                if (!hasFlash) continue
                val facing = chars.get(CameraCharacteristics.LENS_FACING)
                if (facing == CameraCharacteristics.LENS_FACING_BACK) {
                    chosenId = id
                    break
                } else if (chosenId == null) {
                    chosenId = id
                }
            }

            if (chosenId == null) {
                return failure("toggle_flashlight", "This device does not have a flashlight.")
            }

            cm.setTorchMode(chosenId, enabled)
            success(
                toolName = "toggle_flashlight",
                output = if (enabled) "Flashlight turned ON." else "Flashlight turned OFF.",
                artifacts = mapOf("enabled" to enabled.toString())
            )
        } catch (t: Throwable) {
            failure("toggle_flashlight", "Could not toggle flashlight: ${t.message ?: t.javaClass.simpleName}")
        }
    }

    override suspend fun adjustVolume(direction: String, stream: String): ToolExecutionResult {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return failure("adjust_volume", "Audio service is unavailable.")

        val streamType = when (stream.trim().lowercase(Locale.ROOT)) {
            "ring", "ringer" -> AudioManager.STREAM_RING
            "alarm" -> AudioManager.STREAM_ALARM
            "notification", "notifications" -> AudioManager.STREAM_NOTIFICATION
            "call", "voice" -> AudioManager.STREAM_VOICE_CALL
            else -> AudioManager.STREAM_MUSIC
        }
        val maxVol = am.getStreamMaxVolume(streamType).coerceAtLeast(1)
        val rawDir = direction.trim().lowercase(Locale.ROOT)
        val percentMatch = Regex("""(\d{1,3})\s*%?""").matchEntire(rawDir)

        return try {
            if (percentMatch != null) {
                val pct = percentMatch.groupValues[1].toInt().coerceIn(0, 100)
                val target = ((pct / 100f) * maxVol).roundToInt().coerceIn(0, maxVol)
                am.setStreamVolume(streamType, target, AudioManager.FLAG_SHOW_UI)
            } else {
                when (rawDir) {
                    "up", "increase", "raise", "louder", "+" ->
                        am.adjustStreamVolume(streamType, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                    "down", "decrease", "lower", "quieter", "-" ->
                        am.adjustStreamVolume(streamType, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                    "mute", "silent", "off" ->
                        am.adjustStreamVolume(streamType, AudioManager.ADJUST_MUTE, AudioManager.FLAG_SHOW_UI)
                    "unmute", "on" ->
                        am.adjustStreamVolume(streamType, AudioManager.ADJUST_UNMUTE, AudioManager.FLAG_SHOW_UI)
                    "max", "full" ->
                        am.setStreamVolume(streamType, maxVol, AudioManager.FLAG_SHOW_UI)
                    else ->
                        return failure("adjust_volume", "Unsupported volume direction '$direction'. Use up, down, mute, unmute, max, or 0-100%.")
                }
            }

            val currentVol = am.getStreamVolume(streamType)
            val currentPct = ((currentVol.toFloat() / maxVol.toFloat()) * 100f).roundToInt()
            success(
                toolName = "adjust_volume",
                output = "${stream.ifBlank { "media" }} volume is now $currentPct% ($currentVol/$maxVol).",
                artifacts = mapOf("stream" to stream, "percent" to currentPct.toString())
            )
        } catch (t: SecurityException) {
            failure("adjust_volume", "Volume change blocked by Do Not Disturb policy: ${t.message}")
        } catch (t: Throwable) {
            failure("adjust_volume", "Failed to adjust volume: ${t.message}")
        }
    }

    override suspend fun getBatteryAndDeviceStatus(): ToolExecutionResult {
        val batteryIntent = try {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        } catch (_: Throwable) {
            null
        }

        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val batteryPct = if (level >= 0 && scale > 0) ((level * 100f) / scale).roundToInt() else -1

        val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        val plugged = when (batteryIntent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1) ?: -1) {
            BatteryManager.BATTERY_PLUGGED_AC -> "AC"
            BatteryManager.BATTERY_PLUGGED_USB -> "USB"
            BatteryManager.BATTERY_PLUGGED_WIRELESS -> "Wireless"
            else -> "Battery"
        }

        val tempTenths = batteryIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
            ?: Int.MIN_VALUE
        val tempC = if (tempTenths != Int.MIN_VALUE) tempTenths / 10f else Float.NaN

        val now = Date()
        val timeStr = SimpleDateFormat("HH:mm", Locale.getDefault()).format(now)
        val dateStr = SimpleDateFormat("EEE, dd MMM yyyy", Locale.getDefault()).format(now)
        val networkType = detectNetworkType()
        val model = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
        val androidVer = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"

        val summary = buildString {
            appendLine("Time: $timeStr ($dateStr)")
            appendLine("Device: $model | $androidVer")
            append("Battery: ")
            if (batteryPct >= 0) append("$batteryPct%") else append("unknown")
            append(if (isCharging) " (Charging via $plugged)" else " (Discharging)")
            if (!tempC.isNaN()) append(" | Temp: ${"%.1f".format(Locale.US, tempC)}°C")
            appendLine()
            append("Network: $networkType")
        }

        val artifacts = buildMap {
            put("time", timeStr)
            put("date", dateStr)
            put("model", model)
            put("androidVersion", androidVer)
            put("network", networkType)
            if (batteryPct >= 0) put("batteryPercent", batteryPct.toString())
            put("charging", isCharging.toString())
            if (!tempC.isNaN()) put("temperatureC", "%.1f".format(Locale.US, tempC))
        }

        return success("device_status", summary, artifacts)
    }

    override suspend fun createAlarmOrTimer(
        label: String,
        hour: Int?,
        minute: Int?,
        durationSeconds: Int?
    ): ToolExecutionResult {
        if (durationSeconds != null && durationSeconds > 0) {
            val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
                putExtra(AlarmClock.EXTRA_LENGTH, durationSeconds)
                if (label.isNotBlank()) putExtra(AlarmClock.EXTRA_MESSAGE, label)
                putExtra(AlarmClock.EXTRA_SKIP_UI, false)
            }
            return startActivitySafe(
                intent = intent,
                toolName = "set_timer",
                successMessage = "Timer set for ${durationSeconds}s${if (label.isNotBlank()) " ($label)" else ""}",
                artifacts = mapOf("seconds" to durationSeconds.toString(), "label" to label)
            )
        }

        if (hour != null) {
            if (hour !in 0..23) {
                return failure("set_alarm", "Invalid hour $hour. Must be between 0 and 23.")
            }
            val min = (minute ?: 0)
            if (min !in 0..59) {
                return failure("set_alarm", "Invalid minute $min. Must be between 0 and 59.")
            }
            val formatted = String.format(Locale.US, "%02d:%02d", hour, min)
            val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                putExtra(AlarmClock.EXTRA_HOUR, hour)
                putExtra(AlarmClock.EXTRA_MINUTES, min)
                if (label.isNotBlank()) putExtra(AlarmClock.EXTRA_MESSAGE, label)
                putExtra(AlarmClock.EXTRA_SKIP_UI, false)
            }
            return startActivitySafe(
                intent = intent,
                toolName = "set_alarm",
                successMessage = "Alarm set for $formatted${if (label.isNotBlank()) " ($label)" else ""}",
                artifacts = mapOf("time" to formatted, "label" to label)
            )
        }

        return failure("create_alarm_or_timer", "Provide either hour/minute for an alarm or durationSeconds for a timer.")
    }

    override suspend fun shareText(text: String, title: String?): ToolExecutionResult {
        if (text.isBlank()) return failure("share_text", "Cannot share empty text.")

        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
            if (!title.isNullOrBlank()) {
                putExtra(Intent.EXTRA_SUBJECT, title)
                putExtra(Intent.EXTRA_TITLE, title)
            }
        }
        val chooser = Intent.createChooser(sendIntent, title?.takeIf { it.isNotBlank() } ?: "Share via")
        return startActivitySafe(
            intent = chooser,
            toolName = "share_text",
            successMessage = "Opened share sheet."
        )
    }

    override suspend fun openTermuxCommand(command: String): ToolExecutionResult {
        val termuxIntent = packageManager.getLaunchIntentForPackage(TERMUX_PACKAGE)
            ?: return failure("open_termux", "Termux ($TERMUX_PACKAGE) is not installed on this device.")

        if (command.isNotBlank()) {
            setClipboard(command)
        }

        return startActivitySafe(
            intent = termuxIntent,
            toolName = "open_termux",
            successMessage = if (command.isNotBlank()) {
                "Opened Termux and copied command to clipboard: $command"
            } else {
                "Opened Termux."
            },
            artifacts = mapOf("command" to command)
        )
    }

    private fun startActivitySafe(
        intent: Intent,
        toolName: String,
        successMessage: String,
        artifacts: Map<String, String> = emptyMap()
    ): ToolExecutionResult {
        return try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            success(toolName, successMessage, artifacts)
        } catch (_: ActivityNotFoundException) {
            failure(toolName, "No app on this device can handle this action.")
        } catch (t: SecurityException) {
            failure(toolName, "Permission denied while starting activity: ${t.message}")
        } catch (t: Throwable) {
            failure(toolName, "Failed to launch action: ${t.message ?: t.javaClass.simpleName}")
        }
    }

    private fun findBestAppMatch(
        query: String,
        installed: List<Pair<String, String>>
    ): Pair<String, String>? {
        if (installed.isEmpty()) return null
        val queryTokens = query.split(Regex("""\s+""")).filter { it.isNotBlank() }
        // Refuse to fuzzy-match multi-step sentences (e.g. "youtube and on any songs") as a single app name.
        if (queryTokens.size >= 3 && queryTokens.any { it in MULTI_STEP_GUARD_TOKENS }) {
            return null
        }

        return installed
            .mapNotNull { entry ->
                val labelLower = entry.first.lowercase(Locale.ROOT)
                val pkgLower = entry.second.lowercase(Locale.ROOT)
                val score = when {
                    labelLower == query -> 100
                    pkgLower == query -> 95
                    labelLower.startsWith(query) -> 80
                    labelLower.contains(query) -> 65
                    pkgLower.substringAfterLast('.').contains(query) -> 55
                    queryTokens.isNotEmpty() && queryTokens.all { labelLower.contains(it) } -> 50
                    else -> {
                        val overlap = queryTokens.count { token ->
                            token.length >= 2 && (labelLower.contains(token) || pkgLower.contains(token))
                        }
                        val minRequired = if (queryTokens.size >= 3) (queryTokens.size + 1) / 2 else 1
                        if (overlap >= minRequired && overlap > 0) overlap * 15 else 0
                    }
                }
                if (score > 0) entry to score else null
            }
            .maxByOrNull { it.second }
            ?.first
    }

    private fun buildFallbackAppIntent(normalizedName: String): Intent? = when (normalizedName) {
        "settings", "system settings" -> Intent(Settings.ACTION_SETTINGS)
        "camera" -> Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
        "clock", "alarm", "alarms", "timer" -> Intent(AlarmClock.ACTION_SHOW_ALARMS)
        "phone", "dialer", "call" -> Intent(Intent.ACTION_DIAL)
        "messages", "sms", "text" -> Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:"))
        "email", "mail", "gmail" -> Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_EMAIL)
        "browser", "chrome", "web" -> Intent(Intent.ACTION_VIEW, Uri.parse("https://"))
        "calculator", "calc" -> Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_CALCULATOR)
        "calendar" -> Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_CALENDAR)
        "contacts" -> Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_CONTACTS)
        "gallery", "photos" -> Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_GALLERY)
        "music", "spotify" -> Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_MUSIC)
        "maps", "google maps" -> Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0"))
        else -> null
    }

    private fun detectNetworkType(): String {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return "Unknown"
        return try {
            val network = cm.activeNetwork ?: return "Offline"
            val caps = cm.getNetworkCapabilities(network) ?: return "Offline"
            when {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Cellular"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
                else -> "Connected"
            }
        } catch (_: Throwable) {
            "Unknown"
        }
    }

    private fun success(
        toolName: String,
        output: String,
        artifacts: Map<String, String> = emptyMap()
    ) = ToolExecutionResult(
        callId = "$toolName-${System.currentTimeMillis()}",
        toolName = toolName,
        success = true,
        output = output,
        error = null,
        artifacts = artifacts
    )

    private fun failure(toolName: String, message: String) = ToolExecutionResult(
        callId = "$toolName-${System.currentTimeMillis()}",
        toolName = toolName,
        success = false,
        output = "",
        error = message
    )

    companion object {
        private const val TERMUX_PACKAGE = "com.termux"

        private val APP_ALIASES: Map<String, List<String>> = mapOf(
            "chrome" to listOf("com.android.chrome"),
            "youtube" to listOf("com.google.android.youtube"),
            "whatsapp" to listOf("com.whatsapp", "com.whatsapp.w4b"),
            "settings" to listOf("com.android.settings"),
            "camera" to listOf("com.android.camera", "com.android.camera2", "com.google.android.GoogleCamera"),
            "maps" to listOf("com.google.android.apps.maps"),
            "google maps" to listOf("com.google.android.apps.maps"),
            "gmail" to listOf("com.google.android.gm"),
            "spotify" to listOf("com.spotify.music"),
            "clock" to listOf("com.google.android.deskclock", "com.android.deskclock"),
            "calculator" to listOf("com.google.android.calculator", "com.android.calculator2"),
            "calc" to listOf("com.google.android.calculator", "com.android.calculator2"),
            "phone" to listOf("com.google.android.dialer", "com.android.dialer"),
            "dialer" to listOf("com.google.android.dialer", "com.android.dialer"),
            "messages" to listOf("com.google.android.apps.messaging", "com.android.mms"),
            "sms" to listOf("com.google.android.apps.messaging", "com.android.mms"),
            "photos" to listOf("com.google.android.apps.photos"),
            "calendar" to listOf("com.google.android.calendar"),
            "contacts" to listOf("com.google.android.contacts", "com.android.contacts"),
            "play store" to listOf("com.android.vending"),
            "termux" to listOf(TERMUX_PACKAGE),
            "telegram" to listOf("org.telegram.messenger"),
            "instagram" to listOf("com.instagram.android"),
            "files" to listOf("com.google.android.apps.nbu.files", "com.android.documentsui"),
            // Hindi / Devanagari aliases
            "यूट्यूब" to listOf("com.google.android.youtube"),
            "व्हाट्सऐप" to listOf("com.whatsapp", "com.whatsapp.w4b"),
            "व्हाट्सएप" to listOf("com.whatsapp", "com.whatsapp.w4b"),
            "क्रोम" to listOf("com.android.chrome"),
            "सेटिंग्स" to listOf("com.android.settings"),
            "सेटिंग" to listOf("com.android.settings"),
            "कैमरा" to listOf("com.android.camera", "com.android.camera2", "com.google.android.GoogleCamera"),
            "मैप्स" to listOf("com.google.android.apps.maps"),
            "कैलकुलेटर" to listOf("com.google.android.calculator", "com.android.calculator2"),
            "घड़ी" to listOf("com.google.android.deskclock", "com.android.deskclock"),
            "अलार्म" to listOf("com.google.android.deskclock", "com.android.deskclock"),
            "फ़ोन" to listOf("com.google.android.dialer", "com.android.dialer"),
            "फोन" to listOf("com.google.android.dialer", "com.android.dialer"),
            "मैसेज" to listOf("com.google.android.apps.messaging", "com.android.mms"),
            "जीमेल" to listOf("com.google.android.gm"),
            "फोटो" to listOf("com.google.android.apps.photos"),
            "फ़ोटो" to listOf("com.google.android.apps.photos"),
            "कैलेंडर" to listOf("com.google.android.calendar"),
            "कॉन्टैक्ट्स" to listOf("com.google.android.contacts", "com.android.contacts"),
            "प्ले स्टोर" to listOf("com.android.vending"),
            "स्पॉटिफाई" to listOf("com.spotify.music"),
            "टेलीग्राम" to listOf("org.telegram.messenger"),
            "इंस्टाग्राम" to listOf("com.instagram.android"),
            "फ़ाइलें" to listOf("com.google.android.apps.nbu.files", "com.android.documentsui"),
            "फाइलें" to listOf("com.google.android.apps.nbu.files", "com.android.documentsui")
        )

        private val MULTI_STEP_GUARD_TOKENS = setOf(
            "and", "then", "after", "also", "aur", "phir", "fir", "baad",
            "play", "search", "find", "scroll", "swipe", "tap", "click", "type",
            "bajao", "chalao", "lagao", "dhoondo", "dhundho", "kholo", "bhejo"
        )
    }
}
