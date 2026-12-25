package com.ansu.ai.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.TabRowDefaults.SecondaryIndicator
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ansu.ai.core.model.AuditLogEntry
import com.ansu.ai.core.model.MemoryItem
import com.ansu.ai.core.model.WorkflowMacro
import com.ansu.ai.di.AppContainer
import com.ansu.ai.ui.components.EmptyStatePanel
import com.ansu.ai.ui.components.ObsidianCard
import com.ansu.ai.ui.components.StatusPill
import com.ansu.ai.ui.components.riskLevelColor
import com.ansu.ai.ui.theme.AnsuColors
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

@Composable
fun MemoryScreen(
    container: AppContainer,
    modifier: Modifier = Modifier
) {
    val scope = rememberCoroutineScope()
    val memories by container.memoryRepository.observeMemories().collectAsState(initial = emptyList())
    val auditLogs by container.memoryRepository.observeAuditLogs(limit = 150).collectAsState(initial = emptyList())
    val macros by container.memoryRepository.observeMacros().collectAsState(initial = emptyList())

    var subTab by remember { mutableIntStateOf(0) } // 0 = Memories, 1 = Audit, 2 = Macros
    var searchQuery by remember { mutableStateOf("") }
    var showAddMemoryDialog by remember { mutableStateOf(false) }
    var showResetMemoriesConfirm by remember { mutableStateOf(false) }
    var showAddMacroDialog by remember { mutableStateOf(false) }

    val filteredMemories = remember(memories, searchQuery) {
        val q = searchQuery.trim().lowercase()
        if (q.isEmpty()) memories
        else memories.filter {
            it.content.lowercase().contains(q) ||
                it.category.lowercase().contains(q) ||
                it.tags.any { tag -> tag.lowercase().contains(q) }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(AnsuColors.ObsidianBg)
    ) {
        Surface(
            color = AnsuColors.ObsidianSurface,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Psychology, contentDescription = null, tint = Color(0xFFE879F9), modifier = Modifier.size(22.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Memory & Safety", style = MaterialTheme.typography.titleLarge)
                }
                when (subTab) {
                    0 -> Row {
                        if (memories.isNotEmpty()) {
                            IconButton(onClick = { showResetMemoriesConfirm = true }, modifier = Modifier.size(36.dp)) {
                                Icon(Icons.Rounded.DeleteSweep, contentDescription = "Reset all memories", tint = AnsuColors.SignalRose.copy(alpha = 0.85f))
                            }
                        }
                        IconButton(onClick = { showAddMemoryDialog = true }, modifier = Modifier.size(36.dp)) {
                            Icon(Icons.Rounded.Add, contentDescription = "Add memory", tint = AnsuColors.ElectricCyan)
                        }
                    }
                    1 -> if (auditLogs.isNotEmpty()) {
                        IconButton(
                            onClick = {
                                scope.launch {
                                    container.memoryRepository.clearAuditLogs()
                                    container.notifyUser("Audit log cleared")
                                }
                            },
                            modifier = Modifier.size(36.dp)
                        ) {
                            Icon(Icons.Rounded.DeleteSweep, contentDescription = "Clear audit logs", tint = AnsuColors.TextMuted)
                        }
                    }
                    2 -> IconButton(onClick = { showAddMacroDialog = true }, modifier = Modifier.size(36.dp)) {
                        Icon(Icons.Rounded.Add, contentDescription = "Add macro", tint = AnsuColors.ElectricCyan)
                    }
                }
            }
        }

        TabRow(
            selectedTabIndex = subTab,
            containerColor = AnsuColors.ObsidianSurface,
            contentColor = AnsuColors.ElectricCyan,
            indicator = { positions ->
                SecondaryIndicator(
                    modifier = Modifier.tabIndicatorOffset(positions[subTab]),
                    color = AnsuColors.ElectricCyan
                )
            }
        ) {
            Tab(selected = subTab == 0, onClick = { subTab = 0 }, text = { Text("Memories (${memories.size})") })
            Tab(selected = subTab == 1, onClick = { subTab = 1 }, text = { Text("Audit (${auditLogs.size})") })
            Tab(selected = subTab == 2, onClick = { subTab = 2 }, text = { Text("Macros (${macros.size})") })
        }

        HorizontalDivider(color = AnsuColors.SubtleBorder)

        when (subTab) {
            0 -> {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    singleLine = true,
                    placeholder = { Text("Search memories or tags…", color = AnsuColors.TextMuted) },
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, tint = AnsuColors.ElectricCyan, modifier = Modifier.size(18.dp)) },
                    shape = RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = AnsuColors.CyanBorder,
                        unfocusedBorderColor = AnsuColors.SubtleBorder,
                        focusedContainerColor = AnsuColors.ObsidianElevated,
                        unfocusedContainerColor = AnsuColors.ObsidianElevated,
                        cursorColor = AnsuColors.ElectricCyan
                    )
                )

                if (filteredMemories.isEmpty()) {
                    EmptyStatePanel(
                        icon = Icons.Rounded.Psychology,
                        title = if (searchQuery.isBlank()) "No memories saved yet" else "No matching memories",
                        subtitle = "Tell Ansu \"Remember I prefer dark mode\" or tap + to add preferences and facts.",
                        accent = Color(0xFFE879F9)
                    )
                } else {
                    LazyColumn(
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        items(filteredMemories, key = { it.id }) { item ->
                            MemoryItemCard(
                                item = item,
                                onTogglePin = {
                                    scope.launch { container.memoryRepository.setMemoryPinned(item.id, !item.pinned) }
                                },
                                onDelete = {
                                    scope.launch { container.memoryRepository.deleteMemory(item.id) }
                                }
                            )
                        }
                    }
                }
            }

            1 -> {
                if (auditLogs.isEmpty()) {
                    EmptyStatePanel(
                        icon = Icons.Rounded.History,
                        title = "Audit trail is empty",
                        subtitle = "Every phone, browser, studio, and memory action Ansu executes will be logged here.",
                        accent = AnsuColors.SignalAmber
                    )
                } else {
                    LazyColumn(
                        contentPadding = PaddingValues(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        items(auditLogs, key = { it.id }) { entry ->
                            AuditLogCard(entry = entry)
                        }
                    }
                }
            }

            2 -> {
                if (macros.isEmpty()) {
                    EmptyStatePanel(
                        icon = Icons.Rounded.Bolt,
                        title = "No workflow macros yet",
                        subtitle = "Save reusable multi-step commands and launch them with a single tap.",
                        accent = AnsuColors.ElectricCyan
                    )
                } else {
                    LazyColumn(
                        contentPadding = PaddingValues(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        items(macros, key = { it.id }) { macro ->
                            MacroCard(
                                macro = macro,
                                onRun = {
                                    scope.launch {
                                        container.memoryRepository.incrementMacroUse(macro.id)
                                        container.submitPrompt(macro.triggerPhrase, navigateToAssistant = true)
                                    }
                                },
                                onDelete = {
                                    scope.launch { container.memoryRepository.deleteMacro(macro.id) }
                                }
                            )
                        }
                    }
                }
            }
        }
    }

    if (showAddMemoryDialog) {
        AddMemoryDialog(
            onDismiss = { showAddMemoryDialog = false },
            onSave = { content, category, tags, pinned ->
                showAddMemoryDialog = false
                scope.launch {
                    container.memoryRepository.saveMemory(
                        MemoryItem(
                            id = "mem_${UUID.randomUUID().toString().replace("-", "").take(12)}",
                            category = category,
                            content = content,
                            tags = tags,
                            pinned = pinned
                        )
                    )
                    container.notifyUser("Memory saved")
                }
            }
        )
    }

    if (showResetMemoriesConfirm) {
        AlertDialog(
            onDismissRequest = { showResetMemoriesConfirm = false },
            containerColor = AnsuColors.ObsidianElevated,
            title = { Text("Reset all memories?") },
            text = { Text("This deletes every saved preference and auto-extracted memory.") },
            confirmButton = {
                Button(
                    onClick = {
                        showResetMemoriesConfirm = false
                        scope.launch {
                            container.memoryRepository.clearAllMemories()
                            container.notifyUser("All memories cleared")
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = AnsuColors.SignalRose, contentColor = Color.White)
                ) { Text("Reset All") }
            },
            dismissButton = {
                TextButton(onClick = { showResetMemoriesConfirm = false }) { Text("Cancel") }
            }
        )
    }

    if (showAddMacroDialog) {
        AddMacroDialog(
            onDismiss = { showAddMacroDialog = false },
            onSave = { name, triggerPhrase ->
                showAddMacroDialog = false
                scope.launch {
                    container.memoryRepository.saveMacro(
                        WorkflowMacro(
                            id = "mac_${UUID.randomUUID().toString().replace("-", "").take(12)}",
                            name = name,
                            triggerPhrase = triggerPhrase,
                            stepsJson = "[]"
                        )
                    )
                    container.notifyUser("Macro saved")
                }
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MemoryItemCard(
    item: MemoryItem,
    onTogglePin: () -> Unit,
    onDelete: () -> Unit
) {
    val isAuto = item.tags.any { it.equals("auto", ignoreCase = true) }
    ObsidianCard(
        borderColor = if (item.pinned) AnsuColors.CyanBorder else AnsuColors.SubtleBorder,
        cornerRadius = 15.dp,
        contentPadding = 12.dp
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.content,
                    style = MaterialTheme.typography.bodyLarge
                )
                Spacer(modifier = Modifier.height(6.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    StatusPill(text = item.category.uppercase(), accent = AnsuColors.NeuralViolet)
                    if (isAuto) {
                        StatusPill(text = "AUTO", accent = AnsuColors.SignalMint)
                    }
                    item.tags.filterNot { it.equals("auto", ignoreCase = true) }.take(4).forEach { tag ->
                        StatusPill(text = "#$tag", accent = AnsuColors.TextSecondary)
                    }
                }
            }
            Row {
                IconButton(onClick = onTogglePin, modifier = Modifier.size(32.dp)) {
                    Icon(
                        Icons.Rounded.PushPin,
                        contentDescription = if (item.pinned) "Unpin" else "Pin",
                        tint = if (item.pinned) AnsuColors.ElectricCyan else AnsuColors.TextMuted,
                        modifier = Modifier.size(18.dp)
                    )
                }
                IconButton(onClick = onDelete, modifier = Modifier.size(32.dp)) {
                    Icon(
                        Icons.Rounded.Delete,
                        contentDescription = "Delete memory",
                        tint = AnsuColors.TextMuted,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun AuditLogCard(entry: AuditLogEntry) {
    var expanded by remember { mutableStateOf(false) }
    val riskColor = riskLevelColor(entry.riskLevel)
    val timeText = remember(entry.timestampMs) {
        SimpleDateFormat("MMM d, HH:mm:ss", Locale.getDefault()).format(Date(entry.timestampMs))
    }

    ObsidianCard(
        cornerRadius = 14.dp,
        contentPadding = 12.dp,
        modifier = Modifier.clickable { expanded = !expanded }
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(if (entry.success) AnsuColors.SignalMint else AnsuColors.SignalRose)
            )
            Text(
                text = entry.toolName,
                style = MaterialTheme.typography.titleSmall.copy(fontFamily = FontFamily.Monospace),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            StatusPill(text = entry.riskLevel.name, accent = riskColor)
        }
        Spacer(modifier = Modifier.height(4.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "Decision: ${entry.approvalOutcome}",
                style = MaterialTheme.typography.bodySmall.copy(color = AnsuColors.TextSecondary)
            )
            Text(text = timeText, style = MaterialTheme.typography.bodySmall)
        }
        if (entry.outputSummary.isNotBlank()) {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = entry.outputSummary,
                style = MaterialTheme.typography.bodySmall.copy(
                    color = if (entry.success) AnsuColors.TextPrimary else AnsuColors.SignalRose
                ),
                maxLines = if (expanded) 10 else 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        AnimatedVisibility(visible = expanded && entry.argsJson.isNotBlank()) {
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = AnsuColors.ObsidianBg,
                border = BorderStroke(1.dp, AnsuColors.SubtleBorder),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp)
            ) {
                Text(
                    text = entry.argsJson,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace,
                        color = AnsuColors.ElectricCyan
                    ),
                    modifier = Modifier.padding(8.dp)
                )
            }
        }
    }
}

@Composable
private fun MacroCard(
    macro: WorkflowMacro,
    onRun: () -> Unit,
    onDelete: () -> Unit
) {
    ObsidianCard(cornerRadius = 15.dp, contentPadding = 12.dp) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(macro.name, style = MaterialTheme.typography.titleMedium)
                    StatusPill(text = "${macro.useCount}x", accent = AnsuColors.ElectricCyan)
                }
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text = macro.triggerPhrase,
                    style = MaterialTheme.typography.bodySmall.copy(color = AnsuColors.TextSecondary),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(onClick = onDelete, modifier = Modifier.size(34.dp)) {
                Icon(Icons.Rounded.Delete, contentDescription = "Delete macro", tint = AnsuColors.TextMuted, modifier = Modifier.size(18.dp))
            }
            Button(
                onClick = onRun,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                colors = ButtonDefaults.buttonColors(containerColor = AnsuColors.ElectricCyan, contentColor = Color(0xFF04141A))
            ) {
                Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(3.dp))
                Text("Run", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
private fun AddMemoryDialog(
    onDismiss: () -> Unit,
    onSave: (content: String, category: String, tags: List<String>, pinned: Boolean) -> Unit
) {
    var content by remember { mutableStateOf("") }
    var category by remember { mutableStateOf("preference") }
    var tagsText by remember { mutableStateOf("") }
    var pinned by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = AnsuColors.ObsidianElevated,
        title = { Text("Add Memory") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = content,
                    onValueChange = { content = it },
                    label = { Text("What should Ansu remember?") },
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = category,
                    onValueChange = { category = it },
                    label = { Text("Category (preference, fact, goal…)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = tagsText,
                    onValueChange = { tagsText = it },
                    label = { Text("Tags (comma separated)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.clickable { pinned = !pinned }
                ) {
                    Checkbox(
                        checked = pinned,
                        onCheckedChange = { pinned = it },
                        colors = CheckboxDefaults.colors(checkedColor = AnsuColors.ElectricCyan)
                    )
                    Text("Pin to top context")
                }
            }
        },
        confirmButton = {
            Button(
                enabled = content.isNotBlank(),
                onClick = {
                    val tags = tagsText.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                    onSave(content.trim(), category.trim().ifBlank { "general" }, tags, pinned)
                },
                colors = ButtonDefaults.buttonColors(containerColor = AnsuColors.ElectricCyan, contentColor = Color(0xFF04141A))
            ) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
private fun AddMacroDialog(
    onDismiss: () -> Unit,
    onSave: (name: String, triggerPhrase: String) -> Unit
) {
    var name by remember { mutableStateOf("") }
    var triggerPhrase by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = AnsuColors.ObsidianElevated,
        title = { Text("Add Workflow Macro") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Shortcut name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = triggerPhrase,
                    onValueChange = { triggerPhrase = it },
                    label = { Text("Command to execute") },
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                enabled = name.isNotBlank() && triggerPhrase.isNotBlank(),
                onClick = { onSave(name.trim(), triggerPhrase.trim()) },
                colors = ButtonDefaults.buttonColors(containerColor = AnsuColors.ElectricCyan, contentColor = Color(0xFF04141A))
            ) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}
