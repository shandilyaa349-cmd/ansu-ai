package com.ansu.ai.phone

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.ansu.ai.accessibility.AnsuAccessibilityService
import com.ansu.ai.accessibility.ScreenControllerHolder
import com.ansu.ai.capture.ScreenCaptureService
import com.ansu.ai.core.model.PermissionStatus

/**
 * Checks live Android runtime and special-access permissions required by Ansu AI.
 */
class PermissionChecker(private val context: Context) {

    fun checkStatus(): PermissionStatus {
        val accessibilityEnabled = isAccessibilityEnabled()
        val mediaProjectionActive = ScreenCaptureService.holder.isCapturing.value
        return PermissionStatus(
            accessibilityEnabled = accessibilityEnabled,
            overlayGranted = isOverlayGranted(),
            microphoneGranted = isMicrophoneGranted(),
            notificationsGranted = areNotificationsGranted(),
            batteryOptimizationIgnored = isBatteryOptimizationIgnored(),
            screenCaptureReady = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && accessibilityEnabled) ||
                mediaProjectionActive,
            mediaProjectionActive = mediaProjectionActive
        )
    }

    fun isAccessibilityEnabled(): Boolean {
        if (ScreenControllerHolder.isConnected.value) return true

        val enabledServices = try {
            Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            )
        } catch (_: Throwable) {
            null
        } ?: return false

        val fullName = "${context.packageName}/${AnsuAccessibilityService::class.java.name}"
        val shortName = "${context.packageName}/.accessibility.AnsuAccessibilityService"

        return enabledServices
            .split(':')
            .any { entry ->
                entry.equals(fullName, ignoreCase = true) ||
                    entry.equals(shortName, ignoreCase = true)
            }
    }

    fun isOverlayGranted(): Boolean {
        return try {
            Settings.canDrawOverlays(context)
        } catch (_: Throwable) {
            false
        }
    }

    fun isMicrophoneGranted(): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun areNotificationsGranted(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            try {
                NotificationManagerCompat.from(context).areNotificationsEnabled()
            } catch (_: Throwable) {
                true
            }
        }
    }

    fun isBatteryOptimizationIgnored(): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
        return try {
            pm.isIgnoringBatteryOptimizations(context.packageName)
        } catch (_: Throwable) {
            false
        }
    }

    fun missingPermissions(): List<String> {
        val status = checkStatus()
        return buildList {
            if (!status.accessibilityEnabled) add("accessibility")
            if (!status.overlayGranted) add("overlay")
            if (!status.microphoneGranted) add("microphone")
            if (!status.notificationsGranted) add("notifications")
            if (!status.batteryOptimizationIgnored) add("battery_optimization")
        }
    }
}
