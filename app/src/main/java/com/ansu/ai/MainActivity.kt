package com.ansu.ai

import android.Manifest
import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.ansu.ai.core.model.MainTab
import com.ansu.ai.di.AppContainer
import com.ansu.ai.overlay.OverlayBridge
import com.ansu.ai.ui.screens.AssistantScreen
import com.ansu.ai.ui.screens.BrowserScreen
import com.ansu.ai.ui.screens.MemoryScreen
import com.ansu.ai.ui.screens.SettingsScreen
import com.ansu.ai.ui.screens.SetupScreen
import com.ansu.ai.ui.screens.StudioScreen
import com.ansu.ai.ui.theme.AnsuColors
import com.ansu.ai.ui.theme.AnsuTheme

private data class NavTabItem(
    val tab: MainTab,
    val label: String,
    val icon: ImageVector
)

private val bottomNavTabs = listOf(
    NavTabItem(MainTab.ASSISTANT, "Assistant", Icons.Rounded.AutoAwesome),
    NavTabItem(MainTab.BROWSER, "Browser", Icons.Rounded.Language),
    NavTabItem(MainTab.STUDIO, "Studio", Icons.Rounded.Code),
    NavTabItem(MainTab.MEMORY, "Memory", Icons.Rounded.Psychology),
    NavTabItem(MainTab.SETUP, "Setup", Icons.Rounded.Security),
    NavTabItem(MainTab.SETTINGS, "Settings", Icons.Rounded.Tune)
)

class MainActivity : ComponentActivity() {

    private lateinit var appContainer: AppContainer

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)

        appContainer = AppContainer.getOrCreate(applicationContext)

        setContent {
            AnsuTheme {
                AnsuRootApp(container = appContainer)
            }
        }
    }

    override fun onDestroy() {
        // Keep AppContainer alive while FloatingAssistantService is running so orb taps,
        // voice capture, and approval callbacks continue to work over other apps.
        if (isFinishing && ::appContainer.isInitialized && !OverlayBridge.isOverlayVisible.value) {
            appContainer.shutdown()
        }
        super.onDestroy()
    }
}

@Composable
private fun AnsuRootApp(container: AppContainer) {
    val context = LocalContext.current
    val selectedTab by container.selectedTab.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }
    val lifecycleOwner = LocalLifecycleOwner.current

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        container.refreshPermissions()
        container.notifyUser(
            if (granted) "Microphone enabled — tap the character to talk!"
            else "Microphone permission denied."
        )
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        container.refreshPermissions()
        container.notifyUser(
            if (granted) "Notifications enabled."
            else "Notifications denied."
        )
    }

    val screenCaptureLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            val started = container.startScreenCapture(result.resultCode, data)
            container.notifyUser(
                if (started) "Live Screen Watch enabled (in-memory only)."
                else "Could not start live screen capture."
            )
        } else {
            container.notifyUser("Screen capture permission cancelled.")
        }
        container.refreshPermissions()
    }

    DisposableEffect(lifecycleOwner, container) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                container.refreshPermissions()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    LaunchedEffect(container) {
        container.snackbarMessages.collect { message ->
            snackbarHostState.showSnackbar(message)
        }
    }

    val requestMic: () -> Unit = {
        micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
    }
    val requestNotifications: () -> Unit = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    val requestScreenCapture: () -> Unit = {
        val mgr = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
        if (mgr != null) {
            runCatching {
                screenCaptureLauncher.launch(mgr.createScreenCaptureIntent())
            }.onFailure {
                container.notifyUser("Screen capture prompt unavailable on this device.")
            }
        } else {
            container.notifyUser("MediaProjection service not available.")
        }
    }

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .background(AnsuColors.ObsidianBg)
            .windowInsetsPadding(WindowInsets.safeDrawing),
        containerColor = AnsuColors.ObsidianBg,
        snackbarHost = {
            SnackbarHost(hostState = snackbarHostState) { data ->
                Snackbar(
                    snackbarData = data,
                    containerColor = AnsuColors.ObsidianHigher,
                    contentColor = AnsuColors.TextPrimary,
                    actionColor = AnsuColors.ElectricCyan
                )
            }
        },
        bottomBar = {
            Column {
                HorizontalDivider(color = AnsuColors.SubtleBorder, thickness = 1.dp)
                NavigationBar(
                    containerColor = AnsuColors.ObsidianSurface,
                    tonalElevation = 0.dp
                ) {
                    bottomNavTabs.forEach { item ->
                        val isSelected = selectedTab == item.tab
                        NavigationBarItem(
                            selected = isSelected,
                            onClick = { container.selectTab(item.tab) },
                            icon = {
                                Icon(
                                    imageVector = item.icon,
                                    contentDescription = item.label,
                                    modifier = Modifier.size(21.dp)
                                )
                            },
                            label = {
                                Text(
                                    text = item.label,
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            alwaysShowLabel = true,
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = AnsuColors.ElectricCyan,
                                selectedTextColor = AnsuColors.ElectricCyan,
                                indicatorColor = AnsuColors.ElectricCyanDim,
                                unselectedIconColor = AnsuColors.TextMuted,
                                unselectedTextColor = AnsuColors.TextMuted
                            )
                        )
                    }
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            Crossfade(targetState = selectedTab, label = "tabCrossfade") { tab ->
                when (tab) {
                    MainTab.ASSISTANT -> AssistantScreen(
                        container = container,
                        onRequestMicPermission = requestMic,
                        onRequestScreenCapture = requestScreenCapture
                    )
                    MainTab.BROWSER -> BrowserScreen(container = container)
                    MainTab.STUDIO -> StudioScreen(container = container)
                    MainTab.MEMORY -> MemoryScreen(container = container)
                    MainTab.SETUP -> SetupScreen(
                        container = container,
                        onRequestMicPermission = requestMic,
                        onRequestNotificationPermission = requestNotifications,
                        onRequestScreenCapture = requestScreenCapture
                    )
                    MainTab.SETTINGS -> SettingsScreen(container = container)
                }
            }
        }
    }
}
