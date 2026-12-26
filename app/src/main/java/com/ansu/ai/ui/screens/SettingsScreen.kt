package com.ansu.ai.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.ui.draw.clip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.ansu.ai.core.model.AiSettings
import com.ansu.ai.core.model.AssistantLanguage
import com.ansu.ai.core.model.AutonomyMode
import com.ansu.ai.core.model.ProviderType
import com.ansu.ai.di.AppContainer
import com.ansu.ai.ui.components.ObsidianCard
import com.ansu.ai.ui.components.StatusPill
import com.ansu.ai.ui.theme.AnsuColors
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private fun providerHint(provider: ProviderType): String = when (provider) {
    ProviderType.LOCAL_OFFLINE -> "Zero API key needed. Instant on-device commands, phone controls, apps, browser & Code Studio."
    ProviderType.GEMINI -> "Free tier available via Google AI Studio (aistudio.google.com). Fast multimodal vision & tool calling."
    ProviderType.GROQ -> "Ultra-fast free tier (console.groq.com) running Llama 3.3 70B & open models."
    ProviderType.OPENROUTER -> "Access dozens of free (:free) open-source & Gemini models via openrouter.ai."
    ProviderType.NVIDIA -> "NVIDIA NIM OpenAI-compatible API (integrate.api.nvidia.com/v1). Default: thinkingmachines/inkling-2-mini with reasoning_effort: low and 30s/120s timeouts."
    ProviderType.OLLAMA -> "100% private local/LAN server running Llama, Qwen, or DeepSeek with zero cloud keys."
    ProviderType.OPENAI_COMPATIBLE -> "Works with Together, Fireworks, DeepSeek, LM Studio, or any OpenAI-compatible endpoint."
}

private fun modelPresetsFor(provider: ProviderType): List<String> = provider.presetModels

private fun autonomyDescription(mode: AutonomyMode): String = when (mode) {
    AutonomyMode.ASK_ALWAYS -> "Ask for confirmation before every mutating phone, browser, or code action."
    AutonomyMode.BALANCED -> "Auto-runs safe actions, asks before medium/high-risk changes or external messages."
    AutonomyMode.AUTONOMOUS_SAFE -> "Runs low and medium-risk steps smoothly. Always asks for calls, SMS, emails, and shell commands."
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    container: AppContainer,
    modifier: Modifier = Modifier
) {
    val scope = rememberCoroutineScope()
    val savedSettings by container.settingsStore.settings.collectAsState()

    var draft by remember(savedSettings) { mutableStateOf(savedSettings) }
    var showApiKey by remember { mutableStateOf(false) }
    var isTesting by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<Pair<Boolean, String>?>(null) }

    val hasChanges = draft != savedSettings

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = AnsuColors.CyanBorder,
        unfocusedBorderColor = AnsuColors.SubtleBorder,
        focusedContainerColor = AnsuColors.ObsidianBg,
        unfocusedContainerColor = AnsuColors.ObsidianBg,
        cursorColor = AnsuColors.ElectricCyan,
        focusedTextColor = AnsuColors.TextPrimary,
        unfocusedTextColor = AnsuColors.TextPrimary
    )

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(AnsuColors.ObsidianBg),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Header
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Tune, contentDescription = null, tint = AnsuColors.ElectricCyan, modifier = Modifier.size(22.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Settings", style = MaterialTheme.typography.titleLarge)
                }
                if (hasChanges) {
                    StatusPill(text = "UNSAVED", accent = AnsuColors.SignalAmber)
                } else {
                    StatusPill(text = "SAVED", accent = AnsuColors.SignalMint)
                }
            }
        }

        // AI Provider Card
        item {
            ObsidianCard(cornerRadius = 18.dp, contentPadding = 14.dp) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = AnsuColors.NeuralViolet, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("AI Provider (Free & Open-Source)", style = MaterialTheme.typography.titleMedium)
                }
                Spacer(modifier = Modifier.height(10.dp))

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ProviderType.entries.forEach { provider ->
                        val selected = draft.provider == provider
                        FilterChip(
                            selected = selected,
                            onClick = {
                                testResult = null
                                draft = draft.copy(
                                    provider = provider,
                                    apiKey = draft.effectiveApiKey(provider),
                                    baseUrl = draft.effectiveBaseUrl(provider),
                                    model = draft.effectiveModel(provider)
                                )
                            },
                            label = { Text(provider.displayName, style = MaterialTheme.typography.labelMedium) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = AnsuColors.NeuralVioletDim,
                                selectedLabelColor = Color(0xFFE9D5FF),
                                containerColor = AnsuColors.ObsidianBg
                            ),
                            border = FilterChipDefaults.filterChipBorder(
                                enabled = true,
                                selected = selected,
                                borderColor = AnsuColors.SubtleBorder,
                                selectedBorderColor = AnsuColors.VioletBorder
                            )
                        )
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = AnsuColors.ObsidianSurface,
                    border = BorderStroke(1.dp, AnsuColors.SubtleBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = providerHint(draft.provider),
                        style = MaterialTheme.typography.bodySmall.copy(color = AnsuColors.TextSecondary),
                        modifier = Modifier.padding(10.dp)
                    )
                }

                if (draft.provider != ProviderType.LOCAL_OFFLINE) {
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedTextField(
                        value = draft.apiKey,
                        onValueChange = {
                            draft = draft.copy(apiKey = it)
                            testResult = null
                        },
                        label = {
                            Text(if (draft.provider.requiresApiKey) "API Key" else "API Key (optional)")
                        },
                        leadingIcon = { Icon(Icons.Rounded.Key, contentDescription = null, tint = AnsuColors.ElectricCyan, modifier = Modifier.size(18.dp)) },
                        trailingIcon = {
                            IconButton(onClick = { showApiKey = !showApiKey }) {
                                Icon(
                                    if (showApiKey) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                    contentDescription = "Toggle key visibility",
                                    tint = AnsuColors.TextMuted
                                )
                            }
                        },
                        visualTransformation = if (showApiKey) VisualTransformation.None else PasswordVisualTransformation(),
                        singleLine = true,
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedTextField(
                        value = draft.baseUrl,
                        onValueChange = {
                            draft = draft.copy(baseUrl = it)
                            testResult = null
                        },
                        label = { Text("Base URL") },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedTextField(
                        value = draft.model,
                        onValueChange = {
                            draft = draft.copy(model = it)
                            testResult = null
                        },
                        label = { Text("Model") },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        modelPresetsFor(draft.provider).forEach { preset ->
                            Surface(
                                onClick = {
                                    draft = draft.copy(model = preset)
                                    testResult = null
                                },
                                shape = RoundedCornerShape(50),
                                color = if (draft.model == preset) AnsuColors.ElectricCyanDim else AnsuColors.ObsidianBg,
                                border = BorderStroke(1.dp, if (draft.model == preset) AnsuColors.CyanBorder else AnsuColors.SubtleBorder)
                            ) {
                                Text(
                                    text = preset,
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontFamily = FontFamily.Monospace,
                                        color = if (draft.model == preset) AnsuColors.ElectricCyan else AnsuColors.TextSecondary
                                    ),
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                isTesting = true
                                testResult = null
                                scope.launch {
                                    val res = container.llmClient.testConnection(draft)
                                    isTesting = false
                                    testResult = res.fold(
                                        onSuccess = { msg -> true to msg },
                                        onFailure = { err -> false to (err.message ?: "Connection failed") }
                                    )
                                }
                            },
                            enabled = !isTesting,
                            border = BorderStroke(1.dp, AnsuColors.CyanBorder)
                        ) {
                            if (isTesting) {
                                CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp, color = AnsuColors.ElectricCyan)
                                Spacer(modifier = Modifier.width(6.dp))
                            }
                            Text("Test Connection", color = AnsuColors.ElectricCyan)
                        }
                    }

                    testResult?.let { (ok, msg) ->
                        Spacer(modifier = Modifier.height(8.dp))
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (ok) AnsuColors.SignalMintDim else AnsuColors.SignalRoseDim,
                            border = BorderStroke(
                                1.dp,
                                if (ok) AnsuColors.SignalMint.copy(alpha = 0.5f) else AnsuColors.SignalRose.copy(alpha = 0.5f)
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    if (ok) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
                                    contentDescription = null,
                                    tint = if (ok) AnsuColors.SignalMint else AnsuColors.SignalRose,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = msg,
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        color = if (ok) AnsuColors.SignalMint else AnsuColors.SignalRose
                                    )
                                )
                            }
                        }
                    }
                }
            }
        }

        // Voice Settings
        item {
            ObsidianCard(cornerRadius = 18.dp, contentPadding = 14.dp) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.RecordVoiceOver, contentDescription = null, tint = AnsuColors.ElectricCyan, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Voice & Speech", style = MaterialTheme.typography.titleMedium)
                }
                Spacer(modifier = Modifier.height(8.dp))
                ToggleRow(
                    title = "Speak Replies",
                    subtitle = "Read assistant responses aloud using on-device TTS",
                    checked = draft.voiceEnabled,
                    onCheckedChange = { draft = draft.copy(voiceEnabled = it) }
                )
                ToggleRow(
                    title = "Continuous Auto-Listen",
                    subtitle = "Re-open microphone automatically after Ansu finishes speaking",
                    checked = draft.autoListen,
                    onCheckedChange = { draft = draft.copy(autoListen = it) }
                )
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Speech Rate", style = MaterialTheme.typography.labelLarge)
                    Text(
                        "${String.format(java.util.Locale.US, "%.1f", draft.speechRate)}x",
                        style = MaterialTheme.typography.labelLarge.copy(color = AnsuColors.ElectricCyan)
                    )
                }
                Slider(
                    value = draft.speechRate,
                    onValueChange = { draft = draft.copy(speechRate = (it * 10f).roundToInt() / 10f) },
                    valueRange = 0.6f..1.8f,
                    colors = SliderDefaults.colors(
                        thumbColor = AnsuColors.ElectricCyan,
                        activeTrackColor = AnsuColors.ElectricCyan,
                        inactiveTrackColor = AnsuColors.ObsidianHigher
                    )
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text("Language (EN / HI / Hinglish)", style = MaterialTheme.typography.labelLarge)
                Spacer(modifier = Modifier.height(6.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    AssistantLanguage.entries.forEach { lang ->
                        val selected = draft.language == lang
                        FilterChip(
                            selected = selected,
                            onClick = { draft = draft.copy(language = lang) },
                            label = { Text(lang.displayName, style = MaterialTheme.typography.labelSmall) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = AnsuColors.ElectricCyanDim,
                                selectedLabelColor = AnsuColors.ElectricCyan,
                                containerColor = AnsuColors.ObsidianBg
                            ),
                            border = FilterChipDefaults.filterChipBorder(
                                enabled = true,
                                selected = selected,
                                borderColor = AnsuColors.SubtleBorder,
                                selectedBorderColor = AnsuColors.CyanBorder
                            )
                        )
                    }
                }
            }
        }

        // Safety & Autonomy
        item {
            ObsidianCard(cornerRadius = 18.dp, contentPadding = 14.dp) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Shield, contentDescription = null, tint = AnsuColors.SignalAmber, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Safety & Autonomy", style = MaterialTheme.typography.titleMedium)
                }
                Spacer(modifier = Modifier.height(8.dp))
                ToggleRow(
                    title = "Manual Takeover Auto-Pause",
                    subtitle = "Automatically pause AI actions the moment you tap or scroll the screen yourself",
                    checked = draft.manualTakeoverAutoPause,
                    onCheckedChange = { draft = draft.copy(manualTakeoverAutoPause = it) }
                )
                Spacer(modifier = Modifier.height(8.dp))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    AutonomyMode.entries.forEach { mode ->
                        val selected = draft.autonomyMode == mode
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (selected) AnsuColors.ElectricCyanDim else AnsuColors.ObsidianBg,
                            border = BorderStroke(1.dp, if (selected) AnsuColors.CyanBorder else AnsuColors.SubtleBorder),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { draft = draft.copy(autonomyMode = mode) }
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Text(
                                    text = mode.name.replace("_", " "),
                                    style = MaterialTheme.typography.titleSmall.copy(
                                        color = if (selected) AnsuColors.ElectricCyan else AnsuColors.TextPrimary
                                    )
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(autonomyDescription(mode), style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        }

        // Action Speed & Continuous Screen Watch
        item {
            ObsidianCard(cornerRadius = 18.dp, contentPadding = 14.dp) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Speed, contentDescription = null, tint = AnsuColors.ElectricCyan, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Execution Speed & Screen Watch", style = MaterialTheme.typography.titleMedium)
                }
                Spacer(modifier = Modifier.height(8.dp))
                Text("AI Speed Mode", style = MaterialTheme.typography.labelLarge)
                Spacer(modifier = Modifier.height(6.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    com.ansu.ai.core.model.ExecutionSpeedMode.entries.forEach { mode ->
                        val selected = draft.speedMode == mode
                        FilterChip(
                            selected = selected,
                            onClick = { draft = draft.copy(speedMode = mode) },
                            label = { Text(mode.displayName, style = MaterialTheme.typography.labelSmall) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = AnsuColors.ElectricCyanDim,
                                selectedLabelColor = AnsuColors.ElectricCyan,
                                containerColor = AnsuColors.ObsidianBg
                            ),
                            border = FilterChipDefaults.filterChipBorder(
                                enabled = true,
                                selected = selected,
                                borderColor = AnsuColors.SubtleBorder,
                                selectedBorderColor = AnsuColors.CyanBorder
                            )
                        )
                    }
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text(draft.speedMode.description, style = MaterialTheme.typography.bodySmall)
                Spacer(modifier = Modifier.height(10.dp))
                val speedLabel = when {
                    draft.actionSpeed <= 0.75f -> "Slow / Watchable"
                    draft.actionSpeed >= 1.5f -> "Fast"
                    else -> "Normal"
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Action Speed", style = MaterialTheme.typography.labelLarge)
                    Text(
                        "${String.format(java.util.Locale.US, "%.1f", draft.actionSpeed)}× · $speedLabel",
                        style = MaterialTheme.typography.labelLarge.copy(color = AnsuColors.ElectricCyan)
                    )
                }
                Slider(
                    value = draft.actionSpeed,
                    onValueChange = { draft = draft.copy(actionSpeed = (it * 10f).roundToInt() / 10f) },
                    valueRange = 0.5f..2.0f,
                    colors = SliderDefaults.colors(
                        thumbColor = AnsuColors.ElectricCyan,
                        activeTrackColor = AnsuColors.ElectricCyan,
                        inactiveTrackColor = AnsuColors.ObsidianHigher
                    )
                )
                ToggleRow(
                    title = "Continuous Screen Watch",
                    subtitle = "Automatically inspect the screen after every AI tap, scroll, or app switch",
                    checked = draft.continuousScreenWatch,
                    onCheckedChange = { draft = draft.copy(continuousScreenWatch = it) }
                )
                ToggleRow(
                    title = "Allow Cloud Screen Upload (Vision)",
                    subtitle = "Off by default for privacy. When enabled, redacted screen snapshots may be sent to vision-capable cloud models (never to text-only models).",
                    checked = draft.allowRemoteScreenUpload,
                    onCheckedChange = { draft = draft.copy(allowRemoteScreenUpload = it) }
                )
                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Watch Interval", style = MaterialTheme.typography.labelLarge)
                    Text(
                        "${draft.screenWatchIntervalMs} ms",
                        style = MaterialTheme.typography.labelLarge.copy(color = AnsuColors.NeuralViolet)
                    )
                }
                Slider(
                    value = draft.screenWatchIntervalMs.toFloat(),
                    onValueChange = { draft = draft.copy(screenWatchIntervalMs = ((it / 100f).roundToInt() * 100L).coerceIn(500L, 3000L)) },
                    valueRange = 500f..3000f,
                    colors = SliderDefaults.colors(
                        thumbColor = AnsuColors.NeuralViolet,
                        activeTrackColor = AnsuColors.NeuralViolet,
                        inactiveTrackColor = AnsuColors.ObsidianHigher
                    )
                )
            }
        }

        // Annotation Appearance
        item {
            val accentPresets = listOf(
                "Cyan" to "#00E5FF",
                "Violet" to "#8B5CF6",
                "Mint" to "#10B981",
                "Amber" to "#F59E0B",
                "Rose" to "#EF4444"
            )
            val textPresets = listOf(
                "Ice" to "#E6FBFF",
                "White" to "#FFFFFF",
                "Mint" to "#D1FAE5",
                "Amber" to "#FEF3C7",
                "Slate" to "#0F172A"
            )
            val bgPresets = listOf(
                "Obsidian" to "#E60F1420",
                "Deep" to "#F007090F",
                "Indigo" to "#E61E1B4B",
                "Light" to "#ECF1F5F9"
            )
            ObsidianCard(cornerRadius = 18.dp, contentPadding = 14.dp) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Palette, contentDescription = null, tint = AnsuColors.NeuralViolet, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Annotation Appearance", style = MaterialTheme.typography.titleMedium)
                }
                Spacer(modifier = Modifier.height(8.dp))
                Text("Accent Color", style = MaterialTheme.typography.labelMedium)
                Spacer(modifier = Modifier.height(4.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    accentPresets.forEach { (label, hex) ->
                        val selected = draft.annotationAccentColor.equals(hex, ignoreCase = true)
                        FilterChip(
                            selected = selected,
                            onClick = { draft = draft.copy(annotationAccentColor = hex) },
                            label = { Text(label, style = MaterialTheme.typography.labelSmall) },
                            leadingIcon = {
                                Box(
                                    modifier = Modifier
                                        .size(12.dp)
                                        .clip(CircleShape)
                                        .background(Color(android.graphics.Color.parseColor(hex)))
                                )
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = AnsuColors.ElectricCyanDim,
                                containerColor = AnsuColors.ObsidianBg
                            ),
                            border = FilterChipDefaults.filterChipBorder(
                                enabled = true,
                                selected = selected,
                                borderColor = AnsuColors.SubtleBorder,
                                selectedBorderColor = AnsuColors.CyanBorder
                            )
                        )
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                Text("Label Text Color", style = MaterialTheme.typography.labelMedium)
                Spacer(modifier = Modifier.height(4.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    textPresets.forEach { (label, hex) ->
                        val selected = draft.annotationTextColor.equals(hex, ignoreCase = true)
                        FilterChip(
                            selected = selected,
                            onClick = { draft = draft.copy(annotationTextColor = hex) },
                            label = { Text(label, style = MaterialTheme.typography.labelSmall) },
                            leadingIcon = {
                                Box(
                                    modifier = Modifier
                                        .size(12.dp)
                                        .clip(CircleShape)
                                        .background(Color(android.graphics.Color.parseColor(hex)))
                                )
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = AnsuColors.ElectricCyanDim,
                                containerColor = AnsuColors.ObsidianBg
                            ),
                            border = FilterChipDefaults.filterChipBorder(
                                enabled = true,
                                selected = selected,
                                borderColor = AnsuColors.SubtleBorder,
                                selectedBorderColor = AnsuColors.CyanBorder
                            )
                        )
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                Text("Pill Background", style = MaterialTheme.typography.labelMedium)
                Spacer(modifier = Modifier.height(4.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    bgPresets.forEach { (label, hex) ->
                        val selected = draft.annotationBgColor.equals(hex, ignoreCase = true)
                        FilterChip(
                            selected = selected,
                            onClick = { draft = draft.copy(annotationBgColor = hex) },
                            label = { Text(label, style = MaterialTheme.typography.labelSmall) },
                            leadingIcon = {
                                Box(
                                    modifier = Modifier
                                        .size(12.dp)
                                        .clip(CircleShape)
                                        .background(Color(android.graphics.Color.parseColor(hex)))
                                )
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = AnsuColors.ElectricCyanDim,
                                containerColor = AnsuColors.ObsidianBg
                            ),
                            border = FilterChipDefaults.filterChipBorder(
                                enabled = true,
                                selected = selected,
                                borderColor = AnsuColors.SubtleBorder,
                                selectedBorderColor = AnsuColors.CyanBorder
                            )
                        )
                    }
                }
            }
        }

        // Memory & Orchestrator
        item {
            ObsidianCard(cornerRadius = 18.dp, contentPadding = 14.dp) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Memory, contentDescription = null, tint = Color(0xFFE879F9), modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Memory & Orchestrator", style = MaterialTheme.typography.titleMedium)
                }
                Spacer(modifier = Modifier.height(8.dp))
                ToggleRow(
                    title = "Auto-Memory Extraction",
                    subtitle = "Automatically remember preferences and facts from your messages",
                    checked = draft.autoMemory,
                    onCheckedChange = { draft = draft.copy(autoMemory = it) }
                )
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Max Agent Steps", style = MaterialTheme.typography.labelLarge)
                    Text(
                        "${draft.maxSteps} steps",
                        style = MaterialTheme.typography.labelLarge.copy(color = AnsuColors.ElectricCyan)
                    )
                }
                Slider(
                    value = draft.maxSteps.toFloat(),
                    onValueChange = { draft = draft.copy(maxSteps = it.roundToInt()) },
                    valueRange = 3f..20f,
                    steps = 16,
                    colors = SliderDefaults.colors(
                        thumbColor = AnsuColors.NeuralViolet,
                        activeTrackColor = AnsuColors.NeuralViolet,
                        inactiveTrackColor = AnsuColors.ObsidianHigher
                    )
                )
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedTextField(
                    value = draft.systemPersona,
                    onValueChange = { draft = draft.copy(systemPersona = it) },
                    label = { Text("Custom System Persona") },
                    minLines = 3,
                    maxLines = 6,
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        // Save / Reset Bar
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        container.settingsStore.resetToDefaults()
                        draft = AiSettings()
                        testResult = null
                        container.notifyUser("Settings reset to defaults")
                    },
                    modifier = Modifier.weight(1f),
                    border = BorderStroke(1.dp, AnsuColors.SubtleBorder)
                ) {
                    Icon(Icons.Rounded.RestartAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Reset Defaults", color = AnsuColors.TextSecondary)
                }
                Button(
                    onClick = {
                        container.settingsStore.save(draft)
                        container.notifyUser("Settings saved")
                    },
                    enabled = hasChanges,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AnsuColors.ElectricCyan,
                        contentColor = Color(0xFF04141A),
                        disabledContainerColor = AnsuColors.ObsidianElevated,
                        disabledContentColor = AnsuColors.TextMuted
                    )
                ) {
                    Icon(Icons.Rounded.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Save Settings")
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(subtitle, style = MaterialTheme.typography.bodySmall)
        }
        Spacer(modifier = Modifier.width(8.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color(0xFF04141A),
                checkedTrackColor = AnsuColors.ElectricCyan,
                uncheckedThumbColor = AnsuColors.TextSecondary,
                uncheckedTrackColor = AnsuColors.ObsidianHigher
            )
        )
    }
}
