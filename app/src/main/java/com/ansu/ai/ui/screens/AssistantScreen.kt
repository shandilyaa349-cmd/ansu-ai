package com.ansu.ai.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FlashlightOn
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Screenshot
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ansu.ai.core.model.AgentStep
import com.ansu.ai.core.model.ApprovalRequest
import com.ansu.ai.core.model.AssistantState
import com.ansu.ai.core.model.ChatMessage
import com.ansu.ai.core.model.MainTab
import com.ansu.ai.core.model.MessageRole
import com.ansu.ai.core.model.ProviderType
import com.ansu.ai.core.model.RiskLevel
import com.ansu.ai.core.model.StepStatus
import com.ansu.ai.di.AppContainer
import com.ansu.ai.overlay.OverlayBridge
import com.ansu.ai.ui.components.AssistantOrb
import com.ansu.ai.ui.components.ObsidianCard
import com.ansu.ai.ui.components.StatusPill
import com.ansu.ai.ui.components.assistantStateColor
import com.ansu.ai.ui.components.assistantStateLabel
import com.ansu.ai.ui.components.riskLevelColor
import com.ansu.ai.ui.components.roleColor
import com.ansu.ai.ui.theme.AnsuColors
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private data class QuickAction(
    val label: String,
    val prompt: String,
    val icon: ImageVector,
    val attachScreen: Boolean = false
)

private val quickActions = listOf(
    QuickAction("Read screen", "Read what's on my screen right now", Icons.Rounded.Visibility, attachScreen = true),
    QuickAction("Create Document", "Create document Project Notes", Icons.Rounded.Code),
    QuickAction("Research Web", "Research latest Android AI tools", Icons.Rounded.Language),
    QuickAction("Build Todo App", "Create a Todo App project in Code Studio", Icons.Rounded.Code),
    QuickAction("Battery", "Check my battery and device status", Icons.Rounded.BatteryChargingFull),
    QuickAction("Flashlight", "Turn on flashlight", Icons.Rounded.FlashlightOn),
    QuickAction("Alarm 7 AM", "Set an alarm for 7:00 AM", Icons.Rounded.Schedule)
)

@Composable
fun AssistantScreen(
    container: AppContainer,
    onRequestMicPermission: () -> Unit,
    onRequestScreenCapture: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current

    val settings by container.settingsStore.settings.collectAsState()
    val orchestratorState by container.orchestrator.state.collectAsState()
    val isRunning by container.orchestrator.isRunning.collectAsState()
    val isPaused by container.orchestrator.isPaused.collectAsState()
    val steps by container.orchestrator.steps.collectAsState()
    val pendingApproval by container.orchestrator.pendingApproval.collectAsState()
    val messages by container.memoryRepository.observeMessages("default").collectAsState(initial = emptyList())

    val isListening by container.voiceEngine.isListening.collectAsState()
    val isSpeaking by container.voiceEngine.isSpeaking.collectAsState()
    val partialTranscript by container.voiceEngine.partialTranscript.collectAsState()
    val voiceLevel by container.voiceEngine.amplitudeFlow.collectAsState()

    val isOverlayVisible by OverlayBridge.isOverlayVisible.collectAsState()
    val isOverlayMinimized by OverlayBridge.isMinimized.collectAsState()
    val isCapturing by container.screenCaptureProvider.isCapturing.collectAsState()
    val attachScreen by container.attachScreenNext.collectAsState()
    val permissionStatus by container.permissionStatus.collectAsState()
    val metrics by com.ansu.ai.core.metrics.RuntimeMetrics.snapshot.collectAsState()

    val effectiveState = when {
        pendingApproval != null -> AssistantState.AWAITING_APPROVAL
        isPaused -> AssistantState.PAUSED
        isListening -> AssistantState.LISTENING
        isSpeaking -> AssistantState.SPEAKING
        else -> orchestratorState
    }

    var composerText by remember { mutableStateOf("") }
    var stepsExpanded by remember { mutableStateOf(true) }
    var showPerfStrip by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.size - 1)
        }
    }

    val sendComposer = {
        val text = composerText.trim()
        if (text.isNotEmpty()) {
            composerText = ""
            container.submitPrompt(text, attachScreen = attachScreen, fromVoice = false)
        } else if (!isRunning && !isSpeaking) {
            if (!permissionStatus.microphoneGranted && !isListening) {
                onRequestMicPermission()
            } else {
                container.toggleVoiceInteraction()
            }
        }
    }

    val handleMicOrOrb = {
        if (!permissionStatus.microphoneGranted && !isListening) {
            onRequestMicPermission()
        } else {
            container.toggleVoiceInteraction()
        }
    }

    val providerBadge = when (settings.provider) {
        ProviderType.LOCAL_OFFLINE -> "LOCAL"
        ProviderType.GEMINI -> "GEMINI"
        ProviderType.GROQ -> "GROQ"
        ProviderType.OPENROUTER -> "OPENROUTER"
        ProviderType.NVIDIA -> "NVIDIA"
        ProviderType.OLLAMA -> "OLLAMA"
        ProviderType.OPENAI_COMPATIBLE -> "OPENAI"
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(Color(0xFF0A1020), AnsuColors.ObsidianBg, AnsuColors.ObsidianBg)
                )
            )
    ) {
        // Compact Hero Header
        Surface(
            color = Color.Transparent,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    AssistantOrb(
                        state = effectiveState,
                        voiceLevel = voiceLevel,
                        onTap = handleMicOrOrb,
                        size = 76.dp
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "Ansu AI",
                                style = MaterialTheme.typography.headlineSmall
                            )
                            StatusPill(
                                text = assistantStateLabel(effectiveState),
                                accent = assistantStateColor(effectiveState),
                                showDot = true
                            )
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            // Provider chip
                            Surface(
                                onClick = { container.selectTab(MainTab.SETTINGS) },
                                shape = RoundedCornerShape(50),
                                color = AnsuColors.NeuralVioletDim,
                                border = BorderStroke(1.dp, AnsuColors.VioletBorder)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        Icons.Rounded.AutoAwesome,
                                        contentDescription = null,
                                        tint = AnsuColors.NeuralViolet,
                                        modifier = Modifier.size(12.dp)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        text = providerBadge,
                                        style = MaterialTheme.typography.labelSmall.copy(color = Color(0xFFD8B4FE))
                                    )
                                }
                            }

                            // Prominent Open Assistant (floating character) chip
                            Surface(
                                onClick = {
                                    if (isOverlayVisible) {
                                        container.stopOverlay()
                                    } else {
                                        container.openAssistant()
                                    }
                                },
                                shape = RoundedCornerShape(50),
                                color = if (isOverlayVisible) AnsuColors.ElectricCyan else AnsuColors.ElectricCyanDim,
                                border = BorderStroke(1.dp, AnsuColors.CyanBorder)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        Icons.Rounded.PictureInPictureAlt,
                                        contentDescription = null,
                                        tint = if (isOverlayVisible) Color(0xFF04141A) else AnsuColors.ElectricCyan,
                                        modifier = Modifier.size(12.dp)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        text = if (isOverlayVisible) "ASSISTANT ON" else "OPEN ASSISTANT",
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            color = if (isOverlayVisible) Color(0xFF04141A) else AnsuColors.ElectricCyan,
                                            fontWeight = FontWeight.Bold
                                        )
                                    )
                                }
                            }

                            // Minimize / Expand floating character chip when overlay is running
                            if (isOverlayVisible) {
                                Surface(
                                    onClick = { container.setOverlayMinimized(!isOverlayMinimized) },
                                    shape = RoundedCornerShape(50),
                                    color = AnsuColors.ObsidianElevated,
                                    border = BorderStroke(1.dp, AnsuColors.SubtleBorder)
                                ) {
                                    Text(
                                        text = if (isOverlayMinimized) "EXPAND" else "MINIMIZE",
                                        style = MaterialTheme.typography.labelSmall.copy(color = AnsuColors.TextPrimary),
                                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                                    )
                                }
                            }

                            // Active language badge
                            val langBadge = when (settings.language) {
                                com.ansu.ai.core.model.AssistantLanguage.AUTO_HINGLISH -> "EN/HI"
                                com.ansu.ai.core.model.AssistantLanguage.ENGLISH_IN -> "EN-IN"
                                com.ansu.ai.core.model.AssistantLanguage.HINDI_IN -> "हिन्दी"
                                com.ansu.ai.core.model.AssistantLanguage.ENGLISH_US -> "EN-US"
                            }
                            Surface(
                                onClick = { container.selectTab(MainTab.SETTINGS) },
                                shape = RoundedCornerShape(50),
                                color = AnsuColors.ObsidianElevated,
                                border = BorderStroke(1.dp, AnsuColors.SubtleBorder)
                            ) {
                                Text(
                                    text = langBadge,
                                    style = MaterialTheme.typography.labelSmall.copy(color = Color(0xFF818CF8)),
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }

                            // Live Screen Watch pill
                            val watchLive = isCapturing || settings.continuousScreenWatch
                            Surface(
                                onClick = {
                                    if (isCapturing) {
                                        container.stopScreenCapture()
                                    } else {
                                        onRequestScreenCapture()
                                    }
                                },
                                shape = RoundedCornerShape(50),
                                color = if (isCapturing) AnsuColors.SignalMintDim else AnsuColors.ObsidianElevated,
                                border = BorderStroke(
                                    1.dp,
                                    if (isCapturing) AnsuColors.SignalMint.copy(alpha = 0.65f) else AnsuColors.SubtleBorder
                                )
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(6.dp)
                                            .clip(CircleShape)
                                            .background(if (isCapturing) AnsuColors.SignalMint else if (watchLive) AnsuColors.ElectricCyan else AnsuColors.TextMuted)
                                    )
                                    Spacer(modifier = Modifier.width(5.dp))
                                    Text(
                                        text = if (isCapturing) "WATCH LIVE" else "LIVE VISION",
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            color = if (isCapturing) AnsuColors.SignalMint else AnsuColors.TextSecondary
                                        )
                                    )
                                }
                            }

                            // See Screen toggle chip
                            Surface(
                                onClick = { container.setAttachScreenNext(!attachScreen) },
                                shape = RoundedCornerShape(50),
                                color = if (attachScreen) AnsuColors.SignalMintDim else AnsuColors.ObsidianElevated,
                                border = BorderStroke(
                                    1.dp,
                                    if (attachScreen) AnsuColors.SignalMint.copy(alpha = 0.55f) else AnsuColors.SubtleBorder
                                )
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        Icons.Rounded.Screenshot,
                                        contentDescription = null,
                                        tint = if (attachScreen) AnsuColors.SignalMint else AnsuColors.TextSecondary,
                                        modifier = Modifier.size(12.dp)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        text = if (attachScreen) "SCREEN +" else "SEE SCREEN",
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            color = if (attachScreen) AnsuColors.SignalMint else AnsuColors.TextSecondary
                                        )
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(6.dp))
                        // Execution Speed Mode selector chips + live performance telemetry toggle
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            com.ansu.ai.core.model.ExecutionSpeedMode.entries.forEach { mode ->
                                val selected = settings.speedMode == mode
                                Surface(
                                    onClick = { container.settingsStore.update { it.copy(speedMode = mode) } },
                                    shape = RoundedCornerShape(50),
                                    color = if (selected) AnsuColors.ElectricCyanDim else AnsuColors.ObsidianElevated,
                                    border = BorderStroke(
                                        1.dp,
                                        if (selected) AnsuColors.ElectricCyan else AnsuColors.SubtleBorder
                                    )
                                ) {
                                    Text(
                                        text = if (mode == com.ansu.ai.core.model.ExecutionSpeedMode.TURBO) "⚡ ${mode.shortLabel}" else mode.shortLabel,
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            color = if (selected) AnsuColors.ElectricCyan else AnsuColors.TextMuted,
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                                        ),
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                    )
                                }
                            }
                            Surface(
                                onClick = { showPerfStrip = !showPerfStrip },
                                shape = RoundedCornerShape(50),
                                color = if (showPerfStrip) AnsuColors.SignalMintDim else AnsuColors.ObsidianElevated,
                                border = BorderStroke(
                                    1.dp,
                                    if (showPerfStrip) AnsuColors.SignalMint.copy(alpha = 0.6f) else AnsuColors.SubtleBorder
                                )
                            ) {
                                Text(
                                    text = metrics.lastLlmTtftMs?.let { "TTFT ${it}ms" }
                                        ?: metrics.lastActionMs?.let { "ACT ${it}ms" }
                                        ?: "PERF",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        color = if (showPerfStrip) AnsuColors.SignalMint else AnsuColors.TextMuted,
                                        fontFamily = FontFamily.Monospace
                                    ),
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }
                        }
                    }

                    if (messages.isNotEmpty()) {
                        IconButton(
                            onClick = {
                                scope.launch {
                                    container.memoryRepository.clearSession("default")
                                    container.orchestrator.clearSteps()
                                    container.notifyUser("Conversation cleared")
                                }
                            }
                        ) {
                            Icon(
                                Icons.Rounded.DeleteSweep,
                                contentDescription = "Clear chat",
                                tint = AnsuColors.TextMuted
                            )
                        }
                    }
                }

                // Collapsible live performance metrics strip (real measured values only)
                AnimatedVisibility(
                    visible = showPerfStrip,
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically()
                ) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = AnsuColors.ObsidianSurface,
                        border = BorderStroke(1.dp, AnsuColors.SubtleBorder),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "TTFT: ${metrics.lastLlmTtftMs?.let { "${it}ms" } ?: "—"}",
                                style = MaterialTheme.typography.labelSmall.copy(color = AnsuColors.ElectricCyan, fontFamily = FontFamily.Monospace)
                            )
                            Text(
                                text = "LLM: ${metrics.lastLlmTotalMs?.let { "${it}ms" } ?: "—"}",
                                style = MaterialTheme.typography.labelSmall.copy(color = AnsuColors.TextSecondary, fontFamily = FontFamily.Monospace)
                            )
                            Text(
                                text = "Action: ${metrics.lastActionMs?.let { "${it}ms" } ?: "—"}",
                                style = MaterialTheme.typography.labelSmall.copy(color = AnsuColors.SignalMint, fontFamily = FontFamily.Monospace)
                            )
                            Text(
                                text = "Frames: ${metrics.framesCaptured} cap / ${metrics.framesSkippedStatic} skip",
                                style = MaterialTheme.typography.labelSmall.copy(color = AnsuColors.TextSecondary, fontFamily = FontFamily.Monospace)
                            )
                            Text(
                                text = "Err/429: ${metrics.totalApiErrors}/${metrics.totalRateLimits}",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    color = if (metrics.totalApiErrors > 0L) AnsuColors.SignalAmber else AnsuColors.TextMuted,
                                    fontFamily = FontFamily.Monospace
                                )
                            )
                        }
                    }
                }

                // Live partial transcript bar
                AnimatedVisibility(
                    visible = isListening && partialTranscript.isNotBlank(),
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically()
                ) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp),
                        shape = RoundedCornerShape(12.dp),
                        color = AnsuColors.ElectricCyanDim,
                        border = BorderStroke(1.dp, AnsuColors.CyanBorder)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Rounded.GraphicEq,
                                contentDescription = null,
                                tint = AnsuColors.ElectricCyan,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = partialTranscript,
                                style = MaterialTheme.typography.bodyMedium.copy(color = AnsuColors.TextPrimary),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }

        HorizontalDivider(color = AnsuColors.SubtleBorder, thickness = 1.dp)

        // Scrollable conversation + approval + steps area
        Box(modifier = Modifier.weight(1f)) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Active Agent Steps Timeline
                if (steps.isNotEmpty()) {
                    item(key = "agent_steps_card") {
                        AgentStepsTimelineCard(
                            steps = steps,
                            expanded = stepsExpanded,
                            onToggleExpand = { stepsExpanded = !stepsExpanded },
                            onClear = { container.orchestrator.clearSteps() }
                        )
                    }
                }

                // Inline Safety Approval Card
                pendingApproval?.let { req ->
                    item(key = "approval_${req.callId}") {
                        SafetyApprovalCard(
                            request = req,
                            onApprove = { container.orchestrator.resolveApproval(req.callId, true) },
                            onDeny = { container.orchestrator.resolveApproval(req.callId, false) }
                        )
                    }
                }

                // Welcome empty state
                if (messages.isEmpty()) {
                    item(key = "welcome_card") {
                        WelcomeConsoleCard(
                            provider = settings.provider,
                            onOpenSetup = { container.selectTab(MainTab.SETUP) },
                            onOpenSettings = { container.selectTab(MainTab.SETTINGS) },
                            onTryPrompt = { prompt ->
                                container.submitPrompt(prompt, fromVoice = false)
                            }
                        )
                    }
                } else {
                    items(items = messages, key = { it.id }) { msg ->
                        ChatMessageBubble(
                            message = msg,
                            onCopy = {
                                clipboard.setText(AnnotatedString(msg.content))
                                container.notifyUser("Copied to clipboard")
                            }
                        )
                    }
                }

                item(key = "bottom_spacer") {
                    Spacer(modifier = Modifier.height(6.dp))
                }
            }
        }

        // Quick-action chip row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            quickActions.forEach { action ->
                FilterChip(
                    selected = false,
                    onClick = {
                        container.submitPrompt(
                            text = action.prompt,
                            attachScreen = action.attachScreen,
                            fromVoice = false
                        )
                    },
                    label = {
                        Text(
                            text = action.label,
                            style = MaterialTheme.typography.labelMedium.copy(color = AnsuColors.TextPrimary)
                        )
                    },
                    leadingIcon = {
                        Icon(
                            action.icon,
                            contentDescription = null,
                            tint = AnsuColors.ElectricCyan,
                            modifier = Modifier.size(16.dp)
                        )
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        containerColor = AnsuColors.ObsidianElevated
                    ),
                    border = FilterChipDefaults.filterChipBorder(
                        enabled = true,
                        selected = false,
                        borderColor = AnsuColors.SubtleBorder
                    ),
                    shape = RoundedCornerShape(50)
                )
            }
        }

        // Live Pause / Resume + Stop action strip while active or paused
        AnimatedVisibility(
            visible = isRunning || isPaused,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically()
        ) {
            Surface(
                color = if (isPaused) Color(0xFF10202C) else Color(0xFF0E1B2A),
                border = BorderStroke(
                    1.dp,
                    if (isPaused) Color(0xFF67E8F9).copy(alpha = 0.5f) else AnsuColors.CyanBorder
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                shape = RoundedCornerShape(14.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(if (isPaused) Color(0xFF67E8F9) else AnsuColors.ElectricCyan)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = if (isPaused) "Task paused — type or Resume" else "Working live — type to steer",
                            style = MaterialTheme.typography.labelMedium.copy(
                                color = if (isPaused) Color(0xFF67E8F9) else AnsuColors.TextPrimary
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                container.orchestrator.manualTakeover("You took control — paused")
                                container.notifyUser("Manual takeover — Ansu paused.")
                            },
                            contentPadding = PaddingValues(horizontal = 9.dp, vertical = 2.dp),
                            border = BorderStroke(1.dp, AnsuColors.SignalAmber.copy(alpha = 0.6f))
                        ) {
                            Text(
                                "Take Over",
                                style = MaterialTheme.typography.labelSmall.copy(color = AnsuColors.SignalAmber)
                            )
                        }
                        OutlinedButton(
                            onClick = {
                                if (isPaused) container.orchestrator.resumeTask()
                                else container.orchestrator.pauseTask()
                            },
                            contentPadding = PaddingValues(horizontal = 9.dp, vertical = 2.dp),
                            border = BorderStroke(1.dp, AnsuColors.CyanBorder)
                        ) {
                            Icon(
                                if (isPaused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                                contentDescription = null,
                                tint = AnsuColors.ElectricCyan,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(modifier = Modifier.width(3.dp))
                            Text(
                                if (isPaused) "Resume" else "Pause",
                                style = MaterialTheme.typography.labelSmall.copy(color = AnsuColors.ElectricCyan)
                            )
                        }
                        OutlinedButton(
                            onClick = {
                                container.voiceEngine.stopSpeaking()
                                container.orchestrator.cancelCurrentTask()
                            },
                            contentPadding = PaddingValues(horizontal = 9.dp, vertical = 2.dp),
                            border = BorderStroke(1.dp, AnsuColors.SignalRose.copy(alpha = 0.6f))
                        ) {
                            Icon(
                                Icons.Rounded.Stop,
                                contentDescription = null,
                                tint = AnsuColors.SignalRose,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(modifier = Modifier.width(3.dp))
                            Text(
                                "Stop",
                                style = MaterialTheme.typography.labelSmall.copy(color = AnsuColors.SignalRose)
                            )
                        }
                    }
                }
            }
        }

        // Bottom composer bar
        Surface(
            color = AnsuColors.ObsidianSurface,
            border = BorderStroke(1.dp, AnsuColors.SubtleBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = composerText,
                    onValueChange = { composerText = it },
                    modifier = Modifier.weight(1f),
                    placeholder = {
                        Text(
                            text = when {
                                isRunning || isPaused -> "Correct or redirect Ansu live..."
                                isListening -> "Listening..."
                                else -> "Ask Ansu to do anything…"
                            },
                            color = if (isRunning || isPaused) AnsuColors.ElectricCyan.copy(alpha = 0.8f) else AnsuColors.TextMuted,
                            style = MaterialTheme.typography.bodyMedium
                        )
                    },
                    maxLines = 3,
                    shape = RoundedCornerShape(22.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = AnsuColors.ElectricCyan.copy(alpha = 0.7f),
                        unfocusedBorderColor = AnsuColors.SubtleBorder,
                        focusedContainerColor = AnsuColors.ObsidianElevated,
                        unfocusedContainerColor = AnsuColors.ObsidianElevated,
                        cursorColor = AnsuColors.ElectricCyan,
                        focusedTextColor = AnsuColors.TextPrimary,
                        unfocusedTextColor = AnsuColors.TextPrimary
                    ),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { sendComposer() })
                )

                if (isRunning || isSpeaking) {
                    Surface(
                        onClick = {
                            container.voiceEngine.stopSpeaking()
                            container.orchestrator.cancelCurrentTask()
                        },
                        shape = CircleShape,
                        color = AnsuColors.SignalRoseDim,
                        border = BorderStroke(1.dp, AnsuColors.SignalRose.copy(alpha = 0.55f)),
                        modifier = Modifier.size(42.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                Icons.Rounded.Stop,
                                contentDescription = "Stop task",
                                tint = AnsuColors.SignalRose,
                                modifier = Modifier.size(21.dp)
                            )
                        }
                    }
                }

                // Always-visible one-click task execution arrow (➤)
                Surface(
                    onClick = sendComposer,
                    shape = CircleShape,
                    color = AnsuColors.ElectricCyan,
                    modifier = Modifier.size(44.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.AutoMirrored.Rounded.Send,
                            contentDescription = if (composerText.isNotBlank()) "Execute instruction" else "Speak and execute",
                            tint = Color(0xFF04141A),
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }

                // Glowing Mic button
                val micActive = isListening
                Surface(
                    onClick = handleMicOrOrb,
                    shape = CircleShape,
                    color = if (micActive) AnsuColors.SignalRose else AnsuColors.NeuralViolet,
                    border = BorderStroke(
                        1.5.dp,
                        if (micActive) Color(0xFFFFA3A3) else AnsuColors.ElectricCyan.copy(alpha = 0.65f)
                    ),
                    modifier = Modifier.size(48.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            if (micActive) Icons.Rounded.Stop else Icons.Rounded.Mic,
                            contentDescription = if (micActive) "Stop listening" else "Start voice command",
                            tint = Color.White,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AgentStepsTimelineCard(
    steps: List<AgentStep>,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    onClear: () -> Unit
) {
    val activeCount = steps.count { it.status == StepStatus.RUNNING || it.status == StepStatus.AWAITING_APPROVAL }
    ObsidianCard(
        containerColor = AnsuColors.ObsidianSurface,
        borderColor = if (activeCount > 0) AnsuColors.CyanBorder else AnsuColors.SubtleBorder,
        cornerRadius = 16.dp,
        contentPadding = 12.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggleExpand),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                Icons.Rounded.Build,
                contentDescription = null,
                tint = AnsuColors.ElectricCyan,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = "Agent Timeline (${steps.size})",
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.weight(1f)
            )
            if (activeCount > 0) {
                CircularProgressIndicator(
                    modifier = Modifier.size(14.dp),
                    strokeWidth = 2.dp,
                    color = AnsuColors.ElectricCyan
                )
                Spacer(modifier = Modifier.width(8.dp))
            }
            TextButton(
                onClick = onClear,
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
            ) {
                Text("Clear", style = MaterialTheme.typography.labelSmall, color = AnsuColors.TextMuted)
            }
            Icon(
                if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                contentDescription = null,
                tint = AnsuColors.TextSecondary,
                modifier = Modifier.size(18.dp)
            )
        }

        AnimatedVisibility(visible = expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                steps.takeLast(8).forEach { step ->
                    val statusColor = when (step.status) {
                        StepStatus.PENDING -> AnsuColors.TextMuted
                        StepStatus.RUNNING -> AnsuColors.ElectricCyan
                        StepStatus.DONE -> AnsuColors.SignalMint
                        StepStatus.FAILED -> AnsuColors.SignalRose
                        StepStatus.SKIPPED -> AnsuColors.TextMuted
                        StepStatus.AWAITING_APPROVAL -> AnsuColors.SignalAmber
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(AnsuColors.ObsidianElevated)
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(statusColor)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = step.title,
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                StatusPill(
                                    text = step.role.name,
                                    accent = roleColor(step.role)
                                )
                            }
                            if (step.detail.isNotBlank()) {
                                Text(
                                    text = step.detail,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = AnsuColors.TextSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = step.status.name.replace("_", " "),
                            style = MaterialTheme.typography.labelSmall.copy(color = statusColor)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SafetyApprovalCard(
    request: ApprovalRequest,
    onApprove: () -> Unit,
    onDeny: () -> Unit
) {
    val accent = riskLevelColor(request.riskLevel)
    val isBlocked = request.riskLevel == RiskLevel.BLOCKED
    ObsidianCard(
        containerColor = Color(0xFF1A1610),
        borderColor = accent.copy(alpha = 0.65f),
        cornerRadius = 18.dp,
        contentPadding = 14.dp
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    if (isBlocked) Icons.Rounded.ErrorOutline else Icons.Rounded.Shield,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = request.title,
                    style = MaterialTheme.typography.titleMedium.copy(color = AnsuColors.TextPrimary)
                )
            }
            StatusPill(text = request.riskLevel.name, accent = accent)
        }

        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = request.explanation,
            style = MaterialTheme.typography.bodyMedium,
            color = AnsuColors.TextPrimary
        )

        Spacer(modifier = Modifier.height(8.dp))
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = AnsuColors.ObsidianBg,
            border = BorderStroke(1.dp, AnsuColors.SubtleBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(10.dp)) {
                Text(
                    text = "Tool: ${request.toolName}",
                    style = MaterialTheme.typography.labelSmall.copy(
                        color = AnsuColors.ElectricCyan,
                        fontFamily = FontFamily.Monospace
                    )
                )
                if (request.argsJson.isNotBlank() && request.argsJson != "{}") {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = request.argsJson.take(260),
                        style = MaterialTheme.typography.bodySmall.copy(
                            color = AnsuColors.TextSecondary,
                            fontFamily = FontFamily.Monospace
                        ),
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedButton(
                onClick = onDeny,
                modifier = Modifier.weight(1f),
                border = BorderStroke(1.dp, AnsuColors.SignalRose.copy(alpha = 0.6f)),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = AnsuColors.SignalRose)
            ) {
                Icon(Icons.Rounded.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Deny")
            }
            Button(
                onClick = onApprove,
                enabled = !isBlocked,
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.buttonColors(
                    containerColor = accent,
                    contentColor = Color(0xFF0A0A0A),
                    disabledContainerColor = AnsuColors.ObsidianHigher,
                    disabledContentColor = AnsuColors.TextMuted
                )
            ) {
                Icon(
                    if (isBlocked) Icons.Rounded.WarningAmber else Icons.Rounded.CheckCircle,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(if (isBlocked) "Blocked" else "Approve")
            }
        }
    }
}

@Composable
private fun ChatMessageBubble(
    message: ChatMessage,
    onCopy: () -> Unit
) {
    val timeText = remember(message.timestampMs) {
        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(message.timestampMs))
    }

    when (message.role) {
        MessageRole.USER -> {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                Surface(
                    shape = RoundedCornerShape(18.dp, 18.dp, 4.dp, 18.dp),
                    color = Color(0xFF0D2E42),
                    border = BorderStroke(1.dp, AnsuColors.CyanBorder),
                    modifier = Modifier.widthIn(max = 310.dp)
                ) {
                    Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                        Text(
                            text = message.content,
                            style = MaterialTheme.typography.bodyLarge.copy(color = AnsuColors.TextPrimary)
                        )
                        Spacer(modifier = Modifier.height(3.dp))
                        Text(
                            text = timeText,
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.align(Alignment.End)
                        )
                    }
                }
            }
        }

        MessageRole.TOOL -> {
            Row(modifier = Modifier.fillMaxWidth()) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = AnsuColors.ObsidianSurface,
                    border = BorderStroke(1.dp, AnsuColors.SubtleBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        StatusPill(
                            text = message.toolName ?: "TOOL",
                            accent = AnsuColors.SignalMint,
                            icon = Icons.Rounded.PlayArrow
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = message.content,
                            style = MaterialTheme.typography.bodySmall.copy(
                                color = AnsuColors.TextSecondary,
                                fontFamily = FontFamily.Monospace
                            ),
                            maxLines = 4,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }

        MessageRole.SYSTEM -> {
            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = AnsuColors.ObsidianSurface,
                    border = BorderStroke(1.dp, AnsuColors.SubtleBorder)
                ) {
                    Text(
                        text = message.content,
                        style = MaterialTheme.typography.labelMedium.copy(color = AnsuColors.TextSecondary),
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                    )
                }
            }
        }

        MessageRole.ASSISTANT -> {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Start
            ) {
                Surface(
                    shape = RoundedCornerShape(18.dp, 18.dp, 18.dp, 4.dp),
                    color = AnsuColors.ObsidianElevated,
                    border = BorderStroke(1.dp, AnsuColors.SubtleBorder),
                    modifier = Modifier.widthIn(max = 330.dp)
                ) {
                    Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    modifier = Modifier
                                        .size(7.dp)
                                        .clip(CircleShape)
                                        .background(AnsuColors.ElectricCyan)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = if (!message.toolName.isNullOrBlank()) "Ansu · ${message.toolName}" else "Ansu",
                                    style = MaterialTheme.typography.labelSmall.copy(color = AnsuColors.ElectricCyan)
                                )
                            }
                            IconButton(
                                onClick = onCopy,
                                modifier = Modifier.size(22.dp)
                            ) {
                                Icon(
                                    Icons.Rounded.ContentCopy,
                                    contentDescription = "Copy reply",
                                    tint = AnsuColors.TextMuted,
                                    modifier = Modifier.size(13.dp)
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(5.dp))
                        Text(
                            text = message.content,
                            style = MaterialTheme.typography.bodyLarge.copy(color = AnsuColors.TextPrimary)
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = timeText,
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun WelcomeConsoleCard(
    provider: ProviderType,
    onOpenSetup: () -> Unit,
    onOpenSettings: () -> Unit,
    onTryPrompt: (String) -> Unit
) {
    ObsidianCard(
        containerColor = AnsuColors.ObsidianSurface,
        borderColor = AnsuColors.CyanBorder.copy(alpha = 0.4f),
        cornerRadius = 20.dp,
        contentPadding = 16.dp
    ) {
        Text(
            text = "Your on-device AI operator",
            style = MaterialTheme.typography.titleLarge
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = if (provider == ProviderType.LOCAL_OFFLINE) {
                "Running in Offline mode with instant local commands. Connect Gemini, Groq, OpenRouter, or Ollama in Settings for full multi-step AI."
            } else {
                "Connected to ${provider.displayName}. Tap the orb to speak, type a goal, or attach your screen."
            },
            style = MaterialTheme.typography.bodyMedium
        )
        Spacer(modifier = Modifier.height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = onOpenSetup,
                modifier = Modifier.weight(1f),
                border = BorderStroke(1.dp, AnsuColors.CyanBorder)
            ) {
                Text("Permissions", color = AnsuColors.ElectricCyan)
            }
            Button(
                onClick = onOpenSettings,
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.buttonColors(
                    containerColor = AnsuColors.NeuralViolet,
                    contentColor = Color.White
                )
            ) {
                Text("AI Provider")
            }
        }
        Spacer(modifier = Modifier.height(10.dp))
        Surface(
            onClick = { onTryPrompt("List my installed apps") },
            shape = RoundedCornerShape(12.dp),
            color = AnsuColors.ObsidianElevated,
            border = BorderStroke(1.dp, AnsuColors.SubtleBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = "Try: \"Open YouTube\", \"Remember I prefer dark mode\", or \"Create a Neon Dodge game\"",
                style = MaterialTheme.typography.bodySmall.copy(color = AnsuColors.TextSecondary),
                modifier = Modifier.padding(10.dp)
            )
        }
    }
}
