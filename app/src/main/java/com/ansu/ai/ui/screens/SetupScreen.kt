package com.ansu.ai.ui.screens

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.BatterySaver
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.RadioButtonChecked
import androidx.compose.material.icons.rounded.Screenshot
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.ansu.ai.di.AppContainer
import com.ansu.ai.overlay.OverlayBridge
import com.ansu.ai.ui.components.ObsidianCard
import com.ansu.ai.ui.components.StatusPill
import com.ansu.ai.ui.theme.AnsuColors

@SuppressLint("BatteryLife")
@Composable
fun SetupScreen(
    container: AppContainer,
    onRequestMicPermission: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onRequestScreenCapture: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val status by container.permissionStatus.collectAsState()
    val isOverlayVisible by OverlayBridge.isOverlayVisible.collectAsState()
    val isCapturing by container.screenCaptureProvider.isCapturing.collectAsState()

    val grantedCount = listOf(
        status.accessibilityEnabled,
        status.overlayGranted,
        status.microphoneGranted,
        status.notificationsGranted,
        status.batteryOptimizationIgnored,
        status.screenCaptureReady
    ).count { it }
    val totalCount = 6

    val openSettingsSafe: (Intent) -> Unit = { intent ->
        runCatching {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }.onFailure {
            container.notifyUser("Could not open system settings screen.")
        }
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(AnsuColors.ObsidianBg),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            ObsidianCard(
                containerColor = AnsuColors.ObsidianSurface,
                borderColor = if (grantedCount == totalCount) AnsuColors.SignalMint.copy(alpha = 0.5f) else AnsuColors.CyanBorder,
                cornerRadius = 20.dp,
                contentPadding = 16.dp
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Rounded.Security,
                            contentDescription = null,
                            tint = AnsuColors.ElectricCyan,
                            modifier = Modifier.size(22.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Phone Control Hub", style = MaterialTheme.typography.titleLarge)
                    }
                    StatusPill(
                        text = "$grantedCount / $totalCount READY",
                        accent = if (grantedCount == totalCount) AnsuColors.SignalMint else AnsuColors.ElectricCyan
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Enable these permissions so Ansu can read your screen, draw live Skydive annotations, float over apps, and respond to voice.",
                    style = MaterialTheme.typography.bodyMedium
                )
                Spacer(modifier = Modifier.height(10.dp))
                LinearProgressIndicator(
                    progress = { grantedCount.toFloat() / totalCount.toFloat() },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(50)),
                    color = if (grantedCount == totalCount) AnsuColors.SignalMint else AnsuColors.ElectricCyan,
                    trackColor = AnsuColors.ObsidianElevated
                )
            }
        }

        // Accessibility Service
        item {
            PermissionControlCard(
                icon = Icons.Rounded.AccessibilityNew,
                title = "Accessibility Service",
                description = "Reads UI hierarchy and performs approved taps, typing, scrolling, and navigation.",
                granted = status.accessibilityEnabled,
                actionLabel = if (status.accessibilityEnabled) "Manage" else "Enable",
                onAction = { openSettingsSafe(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
            )
        }

        // Display Over Other Apps + Live Floating Orb Toggle
        item {
            PermissionControlCard(
                icon = Icons.Rounded.Layers,
                title = "Display Over Other Apps",
                description = "Powers the draggable Floating AI Orb and Skydive-style screen annotations.",
                granted = status.overlayGranted,
                actionLabel = if (status.overlayGranted) "Settings" else "Grant",
                onAction = {
                    val intent = Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:${context.packageName}")
                    )
                    openSettingsSafe(intent)
                },
                extraContent = {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                if (isOverlayVisible) container.stopOverlay() else container.startOverlay()
                            },
                            enabled = status.overlayGranted,
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (isOverlayVisible) AnsuColors.SignalRose else AnsuColors.ElectricCyan,
                                contentColor = if (isOverlayVisible) Color.White else Color(0xFF04141A)
                            )
                        ) {
                            Icon(Icons.Rounded.PictureInPictureAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(if (isOverlayVisible) "Stop Assistant" else "Open Assistant (Floating Character)")
                        }
                        OutlinedButton(
                            onClick = { container.showTestAnnotation() },
                            enabled = status.overlayGranted,
                            border = BorderStroke(1.dp, AnsuColors.VioletBorder)
                        ) {
                            Icon(Icons.Rounded.RadioButtonChecked, contentDescription = null, tint = AnsuColors.NeuralViolet, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Test", color = Color(0xFFE4D8FF))
                        }
                    }
                    if (isOverlayVisible) {
                        Row(
                            modifier = Modifier.padding(top = 6.dp),
                            horizontalArrangement = Arrangement.End
                        ) {
                            OutlinedButton(
                                onClick = { container.overlayController.clearAnnotations() },
                                border = BorderStroke(1.dp, AnsuColors.SubtleBorder)
                            ) {
                                Text("Clear Annotations", style = MaterialTheme.typography.labelMedium, color = AnsuColors.TextSecondary)
                            }
                        }
                    }
                }
            )
        }

        // Microphone
        item {
            PermissionControlCard(
                icon = Icons.Rounded.Mic,
                title = "Microphone",
                description = "Captures real-time voice commands with barge-in interruption.",
                granted = status.microphoneGranted,
                actionLabel = if (status.microphoneGranted) "Granted" else "Allow",
                onAction = onRequestMicPermission,
                actionEnabled = !status.microphoneGranted
            )
        }

        // Notifications
        item {
            PermissionControlCard(
                icon = Icons.Rounded.NotificationsActive,
                title = "Notifications",
                description = "Keeps the foreground orb service stable and surfaces action approvals (Android 13+).",
                granted = status.notificationsGranted,
                actionLabel = if (status.notificationsGranted) "Granted" else "Allow",
                onAction = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        onRequestNotificationPermission()
                    } else {
                        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                        }
                        openSettingsSafe(intent)
                    }
                },
                actionEnabled = !status.notificationsGranted
            )
        }

        // Battery Optimization
        item {
            PermissionControlCard(
                icon = Icons.Rounded.BatterySaver,
                title = "Unrestricted Battery",
                description = "Prevents Android from pausing the floating orb or voice service in the background.",
                granted = status.batteryOptimizationIgnored,
                actionLabel = if (status.batteryOptimizationIgnored) "Done" else "Optimize",
                onAction = {
                    val intent = Intent(
                        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:${context.packageName}")
                    )
                    openSettingsSafe(intent)
                }
            )
        }

        // Screen Capture Readiness + Live MediaProjection
        item {
            PermissionControlCard(
                icon = Icons.Rounded.Screenshot,
                title = "Screen Capture Vision",
                description = if (isCapturing) {
                    "Live MediaProjection stream is ACTIVE (in-memory only, never saved to disk)."
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    "Accessibility API 30+ takeScreenshot() is ready when Accessibility is on. Start Live Vision for continuous MediaProjection frames."
                } else {
                    "Start Live Vision for continuous MediaProjection frames (in-memory only, never saved to disk)."
                },
                granted = status.screenCaptureReady || isCapturing,
                actionLabel = if (status.accessibilityEnabled) "Ready" else "Setup",
                onAction = { openSettingsSafe(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
                actionEnabled = !status.accessibilityEnabled,
                extraContent = {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                if (isCapturing) container.stopScreenCapture() else onRequestScreenCapture()
                            },
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (isCapturing) AnsuColors.SignalRose else AnsuColors.NeuralViolet,
                                contentColor = Color.White
                            )
                        ) {
                            Icon(Icons.Rounded.Screenshot, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(if (isCapturing) "Stop Live Vision" else "Start Live Vision")
                        }
                    }
                }
            )
        }

        item { Spacer(modifier = Modifier.height(12.dp)) }
    }
}

@Composable
private fun PermissionControlCard(
    icon: ImageVector,
    title: String,
    description: String,
    granted: Boolean,
    actionLabel: String,
    onAction: () -> Unit,
    actionEnabled: Boolean = true,
    extraContent: (@Composable () -> Unit)? = null
) {
    val accent = if (granted) AnsuColors.SignalMint else AnsuColors.SignalAmber
    ObsidianCard(
        borderColor = if (granted) AnsuColors.SignalMint.copy(alpha = 0.35f) else AnsuColors.SubtleBorder,
        cornerRadius = 18.dp,
        contentPadding = 14.dp
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(accent.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (granted) Icons.Rounded.CheckCircle else icon,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(22.dp)
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(title, style = MaterialTheme.typography.titleMedium)
                }
                Spacer(modifier = Modifier.height(2.dp))
                Text(description, style = MaterialTheme.typography.bodySmall, color = AnsuColors.TextSecondary)
            }
            Spacer(modifier = Modifier.width(8.dp))
            OutlinedButton(
                onClick = onAction,
                enabled = actionEnabled,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                border = BorderStroke(
                    1.dp,
                    if (granted) AnsuColors.SignalMint.copy(alpha = 0.45f) else AnsuColors.CyanBorder
                )
            ) {
                Text(
                    text = actionLabel,
                    style = MaterialTheme.typography.labelMedium.copy(
                        color = if (!actionEnabled) AnsuColors.TextMuted else if (granted) AnsuColors.SignalMint else AnsuColors.ElectricCyan
                    )
                )
            }
        }
        extraContent?.invoke()
    }
}
