package com.ansu.ai.ui.screens

import android.annotation.SuppressLint
import android.content.Intent
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.TabRowDefaults.SecondaryIndicator
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.ansu.ai.core.model.CreatedDocumentInfo
import com.ansu.ai.core.model.WorkspaceFileInfo
import com.ansu.ai.di.AppContainer
import com.ansu.ai.studio.CodeTemplates
import com.ansu.ai.ui.components.EmptyStatePanel
import com.ansu.ai.ui.components.ObsidianCard
import com.ansu.ai.ui.components.StatusPill
import com.ansu.ai.ui.theme.AnsuColors
import kotlinx.coroutines.launch

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun StudioScreen(
    container: AppContainer,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()

    val projects by container.codeStudioEngine.projects.collectAsState()
    val activeProject by container.codeStudioEngine.activeProject.collectAsState()
    val activeFiles by container.codeStudioEngine.activeFiles.collectAsState()
    val consoleLogs by container.codeStudioEngine.consoleLogs.collectAsState()

    var subTab by remember { mutableIntStateOf(0) } // 0 = Files, 1 = Code, 2 = Preview
    var selectedFilePath by remember { mutableStateOf<String?>(null) }
    var editorText by remember { mutableStateOf("") }
    var editorDirty by remember { mutableStateOf(false) }

    var showNewProjectDialog by remember { mutableStateOf(false) }
    var showNewFileDialog by remember { mutableStateOf(false) }
    var showDeleteProjectConfirm by remember { mutableStateOf(false) }
    var showWorkspaceDialog by remember { mutableStateOf(false) }
    var showDocumentsDialog by remember { mutableStateOf(false) }
    var termuxDialogCommand by remember { mutableStateOf<String?>(null) }

    var previewHtml by remember { mutableStateOf("") }
    var previewReloadKey by remember { mutableIntStateOf(0) }
    var consoleOpen by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        container.codeStudioEngine.refreshProjects()
    }

    LaunchedEffect(activeProject?.id, activeFiles) {
        val current = activeFiles.firstOrNull { it.path == selectedFilePath }
            ?: activeFiles.firstOrNull { it.path == activeProject?.entryFile }
            ?: activeFiles.firstOrNull()
        if (current != null && (!editorDirty || current.path != selectedFilePath)) {
            selectedFilePath = current.path
            editorText = current.content
            editorDirty = false
        } else if (current == null) {
            selectedFilePath = null
            editorText = ""
            editorDirty = false
        }
    }

    LaunchedEffect(activeProject?.id, subTab, previewReloadKey) {
        val projId = activeProject?.id ?: return@LaunchedEffect
        if (subTab == 2) {
            previewHtml = container.codeStudioEngine.buildPreviewHtml(projId)
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(AnsuColors.ObsidianBg)
    ) {
        // Project selector + actions header
        Surface(
            color = AnsuColors.ObsidianSurface,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Rounded.Code,
                            contentDescription = null,
                            tint = AnsuColors.SignalMint,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Code Studio", style = MaterialTheme.typography.titleLarge)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        IconButton(
                            onClick = { showDocumentsDialog = true },
                            modifier = Modifier.size(36.dp)
                        ) {
                            Icon(Icons.Rounded.Description, contentDescription = "Office documents", tint = Color(0xFF818CF8), modifier = Modifier.size(19.dp))
                        }
                        IconButton(
                            onClick = { showWorkspaceDialog = true },
                            modifier = Modifier.size(36.dp)
                        ) {
                            Icon(Icons.Rounded.FolderOpen, contentDescription = "Workspace files", tint = Color(0xFF2DD4BF), modifier = Modifier.size(19.dp))
                        }
                        IconButton(
                            onClick = { showNewProjectDialog = true },
                            modifier = Modifier.size(36.dp)
                        ) {
                            Icon(Icons.Rounded.Add, contentDescription = "New project", tint = AnsuColors.ElectricCyan)
                        }
                        if (activeProject != null) {
                            IconButton(
                                onClick = {
                                    val proj = activeProject ?: return@IconButton
                                    scope.launch {
                                        val intent = container.codeStudioEngine.createShareIntent(proj.id)
                                        if (intent != null) {
                                            runCatching {
                                                context.startActivity(Intent.createChooser(intent, "Share ${proj.name}"))
                                            }.onFailure {
                                                container.notifyUser("Unable to open share sheet.")
                                            }
                                        } else {
                                            container.notifyUser("ZIP export failed for ${proj.name}")
                                        }
                                    }
                                },
                                modifier = Modifier.size(36.dp)
                            ) {
                                Icon(Icons.Rounded.Share, contentDescription = "Export ZIP", tint = AnsuColors.TextPrimary, modifier = Modifier.size(19.dp))
                            }
                            IconButton(
                                onClick = {
                                    val proj = activeProject ?: return@IconButton
                                    scope.launch {
                                        val cmd = container.codeStudioEngine.buildTermuxCommand(proj.id)
                                        val intent = container.codeStudioEngine.createTermuxRunIntent(proj.id)
                                        val launched = runCatching {
                                            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                            context.startActivity(intent)
                                            true
                                        }.getOrDefault(false)
                                        if (!launched) {
                                            termuxDialogCommand = cmd
                                        }
                                    }
                                },
                                modifier = Modifier.size(36.dp)
                            ) {
                                Icon(Icons.Rounded.Terminal, contentDescription = "Open in Termux", tint = AnsuColors.NeuralViolet, modifier = Modifier.size(19.dp))
                            }
                            IconButton(
                                onClick = { showDeleteProjectConfirm = true },
                                modifier = Modifier.size(36.dp)
                            ) {
                                Icon(Icons.Rounded.Delete, contentDescription = "Delete project", tint = AnsuColors.SignalRose.copy(alpha = 0.85f), modifier = Modifier.size(19.dp))
                            }
                        }
                    }
                }

                // Horizontal project selector chips
                if (projects.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        projects.forEach { proj ->
                            val selected = proj.id == activeProject?.id
                            FilterChip(
                                selected = selected,
                                onClick = {
                                    editorDirty = false
                                    scope.launch { container.codeStudioEngine.openProject(proj.id) }
                                },
                                label = { Text(proj.name, maxLines = 1) },
                                leadingIcon = {
                                    Icon(
                                        Icons.Rounded.Folder,
                                        contentDescription = null,
                                        modifier = Modifier.size(15.dp)
                                    )
                                },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = AnsuColors.ElectricCyanDim,
                                    selectedLabelColor = AnsuColors.ElectricCyan,
                                    selectedLeadingIconColor = AnsuColors.ElectricCyan,
                                    containerColor = AnsuColors.ObsidianElevated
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
        }

        // Sub-tabs: Files | Code | Live Preview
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
            Tab(
                selected = subTab == 0,
                onClick = { subTab = 0 },
                text = { Text("Files (${activeFiles.size})") }
            )
            Tab(
                selected = subTab == 1,
                onClick = { subTab = 1 },
                text = { Text(if (editorDirty) "Code *" else "Code") }
            )
            Tab(
                selected = subTab == 2,
                onClick = {
                    subTab = 2
                    previewReloadKey++
                },
                text = { Text("Live Preview") }
            )
        }

        HorizontalDivider(color = AnsuColors.SubtleBorder)

        val currentProject = activeProject
        if (currentProject == null) {
            EmptyStatePanel(
                icon = Icons.Rounded.Code,
                title = "No project yet",
                subtitle = "Create a Web App, Todo App, Calculator, Neon Dodge game, Python CLI, or Compose scaffold.",
                accent = AnsuColors.SignalMint
            )
            Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Button(
                    onClick = { showNewProjectDialog = true },
                    colors = ButtonDefaults.buttonColors(containerColor = AnsuColors.ElectricCyan, contentColor = Color(0xFF04141A))
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null)
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("New Project")
                }
            }
        } else {
            when (subTab) {
                0 -> {
                    // Files Tab
                    Column(modifier = Modifier.fillMaxSize()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column {
                                Text(currentProject.name, style = MaterialTheme.typography.titleMedium)
                                Text(
                                    text = "${currentProject.templateType} · Entry: ${currentProject.entryFile}",
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                            OutlinedButton(
                                onClick = { showNewFileDialog = true },
                                border = BorderStroke(1.dp, AnsuColors.CyanBorder)
                            ) {
                                Icon(Icons.Rounded.Add, contentDescription = null, tint = AnsuColors.ElectricCyan, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("New File", color = AnsuColors.ElectricCyan)
                            }
                        }
                        LazyColumn(
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            items(activeFiles, key = { it.path }) { file ->
                                val isEntry = file.path == currentProject.entryFile
                                ObsidianCard(
                                    containerColor = if (file.path == selectedFilePath) AnsuColors.ObsidianHigher else AnsuColors.ObsidianElevated,
                                    borderColor = if (file.path == selectedFilePath) AnsuColors.CyanBorder else AnsuColors.SubtleBorder,
                                    cornerRadius = 14.dp,
                                    contentPadding = 12.dp,
                                    onClick = {
                                        selectedFilePath = file.path
                                        editorText = file.content
                                        editorDirty = false
                                        subTab = 1
                                    }
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            Icons.Rounded.Description,
                                            contentDescription = null,
                                            tint = if (isEntry) AnsuColors.ElectricCyan else AnsuColors.TextSecondary,
                                            modifier = Modifier.size(20.dp)
                                        )
                                        Spacer(modifier = Modifier.width(10.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = file.path,
                                                style = MaterialTheme.typography.titleSmall.copy(fontFamily = FontFamily.Monospace)
                                            )
                                            Spacer(modifier = Modifier.height(2.dp))
                                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                StatusPill(text = file.language.uppercase(), accent = AnsuColors.SignalMint)
                                                if (isEntry) StatusPill(text = "ENTRY", accent = AnsuColors.ElectricCyan)
                                                Text(
                                                    "${file.content.length} chars",
                                                    style = MaterialTheme.typography.bodySmall
                                                )
                                            }
                                        }
                                        IconButton(
                                            onClick = {
                                                scope.launch {
                                                    container.codeStudioEngine.deleteFile(currentProject.id, file.path)
                                                    if (selectedFilePath == file.path) {
                                                        selectedFilePath = null
                                                        editorDirty = false
                                                    }
                                                }
                                            }
                                        ) {
                                            Icon(
                                                Icons.Rounded.Delete,
                                                contentDescription = "Delete file",
                                                tint = AnsuColors.TextMuted,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                1 -> {
                    // Code Editor Tab
                    Column(modifier = Modifier.fillMaxSize()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(AnsuColors.ObsidianSurface)
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = selectedFilePath ?: "Select a file",
                                style = MaterialTheme.typography.labelLarge.copy(
                                    fontFamily = FontFamily.Monospace,
                                    color = AnsuColors.ElectricCyan
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Surface(
                                    onClick = {
                                        val path = selectedFilePath ?: return@Surface
                                        container.submitPrompt(
                                            text = "Edit the file '$path' in Code Studio project '${currentProject.name}' to improve its UI and add polish.",
                                            navigateToAssistant = true
                                        )
                                    },
                                    shape = RoundedCornerShape(10.dp),
                                    color = AnsuColors.NeuralVioletDim,
                                    border = BorderStroke(1.dp, AnsuColors.VioletBorder)
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = AnsuColors.NeuralViolet, modifier = Modifier.size(14.dp))
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("Ask AI", style = MaterialTheme.typography.labelSmall.copy(color = Color(0xFFE4D8FF)))
                                    }
                                }
                                Button(
                                    onClick = {
                                        val path = selectedFilePath ?: return@Button
                                        scope.launch {
                                            container.codeStudioEngine.writeFile(currentProject.id, path, editorText)
                                            editorDirty = false
                                            container.notifyUser("Saved $path")
                                        }
                                    },
                                    enabled = selectedFilePath != null && editorDirty,
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = AnsuColors.SignalMint,
                                        contentColor = Color(0xFF042016)
                                    )
                                ) {
                                    Icon(Icons.Rounded.Save, contentDescription = null, modifier = Modifier.size(15.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Save", style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }

                        if (selectedFilePath == null) {
                            EmptyStatePanel(
                                icon = Icons.Rounded.Description,
                                title = "No file selected",
                                subtitle = "Pick a file in the Files tab to edit its source code."
                            )
                        } else {
                            OutlinedTextField(
                                value = editorText,
                                onValueChange = {
                                    editorText = it
                                    editorDirty = true
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .padding(8.dp),
                                textStyle = MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    color = AnsuColors.TextPrimary,
                                    lineHeight = MaterialTheme.typography.bodyMedium.lineHeight
                                ),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedContainerColor = Color(0xFF0A0E17),
                                    unfocusedContainerColor = Color(0xFF0A0E17),
                                    focusedBorderColor = AnsuColors.CyanBorder,
                                    unfocusedBorderColor = AnsuColors.SubtleBorder,
                                    cursorColor = AnsuColors.ElectricCyan
                                )
                            )
                        }
                    }
                }

                2 -> {
                    // Live Preview Tab
                    Column(modifier = Modifier.fillMaxSize()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(AnsuColors.ObsidianSurface)
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = AnsuColors.SignalMint, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "Running ${currentProject.name}",
                                    style = MaterialTheme.typography.labelLarge
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                Surface(
                                    onClick = { consoleOpen = !consoleOpen },
                                    shape = RoundedCornerShape(50),
                                    color = if (consoleOpen) AnsuColors.ElectricCyanDim else AnsuColors.ObsidianElevated,
                                    border = BorderStroke(1.dp, if (consoleOpen) AnsuColors.CyanBorder else AnsuColors.SubtleBorder)
                                ) {
                                    Text(
                                        text = "Console (${consoleLogs.size})",
                                        style = MaterialTheme.typography.labelSmall.copy(color = AnsuColors.ElectricCyan),
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                    )
                                }
                                IconButton(
                                    onClick = { previewReloadKey++ },
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(Icons.Rounded.Refresh, contentDescription = "Reload preview", tint = AnsuColors.TextPrimary, modifier = Modifier.size(18.dp))
                                }
                            }
                        }

                        Box(modifier = Modifier.weight(1f)) {
                            AndroidView(
                                modifier = Modifier.fillMaxSize(),
                                factory = { ctx ->
                                    WebView(ctx).apply {
                                        settings.javaScriptEnabled = true
                                        settings.domStorageEnabled = true
                                        settings.allowFileAccess = false
                                        settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                                        webViewClient = WebViewClient()
                                        webChromeClient = WebChromeClient()
                                        addJavascriptInterface(
                                            container.codeStudioEngine.consoleJsBridge,
                                            "AnsuConsoleBridge"
                                        )
                                    }
                                },
                                update = { webView ->
                                    if (previewHtml.isNotBlank()) {
                                        val tagKey = "$previewReloadKey:${previewHtml.hashCode()}"
                                        if (webView.tag != tagKey) {
                                            webView.tag = tagKey
                                            webView.loadDataWithBaseURL(
                                                "https://ansu-studio.local/",
                                                previewHtml,
                                                "text/html",
                                                "utf-8",
                                                null
                                            )
                                        }
                                    }
                                }
                            )
                        }

                        AnimatedVisibility(
                            visible = consoleOpen,
                            enter = expandVertically(),
                            exit = shrinkVertically()
                        ) {
                            Surface(
                                color = AnsuColors.ObsidianSurface,
                                border = BorderStroke(1.dp, AnsuColors.SubtleBorder),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 120.dp, max = 200.dp)
                            ) {
                                Column {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text("Runtime Console", style = MaterialTheme.typography.labelMedium.copy(color = AnsuColors.ElectricCyan))
                                        IconButton(
                                            onClick = { container.codeStudioEngine.clearConsoleLogs() },
                                            modifier = Modifier.size(28.dp)
                                        ) {
                                            Icon(Icons.Rounded.DeleteSweep, contentDescription = "Clear console", tint = AnsuColors.TextMuted, modifier = Modifier.size(16.dp))
                                        }
                                    }
                                    HorizontalDivider(color = AnsuColors.SubtleBorder)
                                    if (consoleLogs.isEmpty()) {
                                        Text(
                                            "No console output yet.",
                                            style = MaterialTheme.typography.bodySmall,
                                            modifier = Modifier.padding(12.dp)
                                        )
                                    } else {
                                        LazyColumn(
                                            contentPadding = PaddingValues(10.dp),
                                            verticalArrangement = Arrangement.spacedBy(3.dp)
                                        ) {
                                            items(consoleLogs) { entry ->
                                                Text(
                                                    text = entry,
                                                    style = MaterialTheme.typography.bodySmall.copy(
                                                        fontFamily = FontFamily.Monospace,
                                                        color = if (entry.contains("[ERROR]")) AnsuColors.SignalRose else AnsuColors.TextSecondary
                                                    )
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showNewProjectDialog) {
        NewProjectDialog(
            onDismiss = { showNewProjectDialog = false },
            onCreate = { name, templateId ->
                showNewProjectDialog = false
                scope.launch {
                    container.codeStudioEngine.createProject(name = name, templateType = templateId)
                    subTab = 2
                    previewReloadKey++
                    container.notifyUser("Created $name")
                }
            }
        )
    }

    if (showNewFileDialog && activeProject != null) {
        var fileName by remember { mutableStateOf("script.js") }
        AlertDialog(
            onDismissRequest = { showNewFileDialog = false },
            containerColor = AnsuColors.ObsidianElevated,
            title = { Text("Create New File") },
            text = {
                OutlinedTextField(
                    value = fileName,
                    onValueChange = { fileName = it },
                    label = { Text("File path (e.g. app.js)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val path = fileName.trim()
                        val proj = activeProject ?: return@Button
                        if (path.isNotEmpty()) {
                            showNewFileDialog = false
                            scope.launch {
                                container.codeStudioEngine.writeFile(proj.id, path, "")
                                selectedFilePath = path
                                editorText = ""
                                editorDirty = false
                                subTab = 1
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = AnsuColors.ElectricCyan, contentColor = Color(0xFF04141A))
                ) { Text("Create") }
            },
            dismissButton = {
                TextButton(onClick = { showNewFileDialog = false }) { Text("Cancel") }
            }
        )
    }

    if (showDeleteProjectConfirm && activeProject != null) {
        val proj = activeProject!!
        AlertDialog(
            onDismissRequest = { showDeleteProjectConfirm = false },
            containerColor = AnsuColors.ObsidianElevated,
            title = { Text("Delete '${proj.name}'?") },
            text = { Text("All project files will be permanently removed from this device.") },
            confirmButton = {
                Button(
                    onClick = {
                        showDeleteProjectConfirm = false
                        scope.launch {
                            container.codeStudioEngine.deleteProject(proj.id)
                            container.notifyUser("Deleted ${proj.name}")
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = AnsuColors.SignalRose, contentColor = Color.White)
                ) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteProjectConfirm = false }) { Text("Cancel") }
            }
        )
    }

    termuxDialogCommand?.let { cmd ->
        AlertDialog(
            onDismissRequest = { termuxDialogCommand = null },
            containerColor = AnsuColors.ObsidianElevated,
            title = { Text("Run in Termux") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Termux isn't installed or blocked intent launch. Copy this command to run manually:",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = AnsuColors.ObsidianBg,
                        border = BorderStroke(1.dp, AnsuColors.SubtleBorder)
                    ) {
                        Text(
                            text = cmd,
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = FontFamily.Monospace,
                                color = AnsuColors.ElectricCyan
                            ),
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        clipboard.setText(AnnotatedString(cmd))
                        container.notifyUser("Command copied")
                        termuxDialogCommand = null
                    }
                ) { Text("Copy") }
            },
            dismissButton = {
                TextButton(onClick = { termuxDialogCommand = null }) { Text("Close") }
            }
        )
    }

    if (showWorkspaceDialog) {
        WorkspaceFilesDialog(
            container = container,
            onDismiss = { showWorkspaceDialog = false }
        )
    }

    if (showDocumentsDialog) {
        DocumentsDialog(
            container = container,
            onDismiss = { showDocumentsDialog = false }
        )
    }
}

@Composable
private fun DocumentsDialog(
    container: AppContainer,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var docs by remember { mutableStateOf<List<CreatedDocumentInfo>>(emptyList()) }
    var docTitle by remember { mutableStateOf("Ansu Summary") }
    var docBody by remember { mutableStateOf("# Overview\n- Key goal completed\n- Next steps ready") }
    var format by remember { mutableStateOf("docx") }
    var pendingDelete by remember { mutableStateOf<CreatedDocumentInfo?>(null) }

    val formats = listOf("docx", "pdf", "xlsx", "csv", "pptx", "md")
    val refresh: () -> Unit = {
        scope.launch {
            docs = runCatching { container.documentStudioEngine.listDocuments() }.getOrDefault(emptyList())
        }
    }

    LaunchedEffect(Unit) { refresh() }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = AnsuColors.ObsidianElevated,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Description, contentDescription = null, tint = Color(0xFF818CF8), modifier = Modifier.size(20.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text("Office Documents Studio")
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = docTitle,
                    onValueChange = { docTitle = it },
                    label = { Text("Title") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    formats.forEach { fmt ->
                        val selected = format == fmt
                        FilterChip(
                            selected = selected,
                            onClick = { format = fmt },
                            label = { Text(fmt.uppercase(), style = MaterialTheme.typography.labelSmall) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = Color(0xFF312E81),
                                selectedLabelColor = Color(0xFFC7D2FE),
                                containerColor = AnsuColors.ObsidianBg
                            )
                        )
                    }
                }
                OutlinedTextField(
                    value = docBody,
                    onValueChange = { docBody = it },
                    label = {
                        Text(
                            when (format) {
                                "xlsx", "csv" -> "CSV rows (first row = headers)"
                                "pptx" -> "Slides (one bullet per line)"
                                else -> "Content (supports # headings & - bullets)"
                            }
                        )
                    },
                    minLines = 3,
                    maxLines = 5,
                    modifier = Modifier.fillMaxWidth()
                )
                Button(
                    onClick = {
                        val title = docTitle.trim().ifBlank { "Ansu Document" }
                        scope.launch {
                            val res = when (format) {
                                "xlsx", "csv" -> {
                                    val lines = docBody.lines().map { it.trim() }.filter { it.isNotEmpty() }
                                    val parsed = lines.map { line -> line.split(",").map { it.trim() } }
                                    val headers = parsed.firstOrNull().orEmpty().ifEmpty { listOf("Item", "Value") }
                                    val rows = if (parsed.size > 1) parsed.drop(1) else listOf(listOf("Sample", "100"))
                                    container.documentStudioEngine.createSpreadsheet(title, headers, rows, format)
                                }
                                "pptx" -> {
                                    val bullets = docBody.lines().map { it.trim().removePrefix("-").removePrefix("*").trim() }.filter { it.isNotEmpty() }
                                    val slides = listOf(
                                        title to bullets.take(5).ifEmpty { listOf("Created offline by Ansu AI") },
                                        "Next Steps" to listOf("Review & refine", "Export or share directly")
                                    )
                                    container.documentStudioEngine.createPresentation(title, slides)
                                }
                                else -> container.documentStudioEngine.createDocument(title, docBody, format)
                            }
                            container.notifyUser(if (res.success) "Created ${format.uppercase()}!" else res.error ?: "Creation failed")
                            refresh()
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF818CF8), contentColor = Color(0xFF0A0D18))
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Create ${format.uppercase()}")
                }

                HorizontalDivider(color = AnsuColors.SubtleBorder)
                Text("Saved Documents (${docs.size})", style = MaterialTheme.typography.labelLarge)
                if (docs.isEmpty()) {
                    Text("No generated documents yet.", style = MaterialTheme.typography.bodySmall)
                } else {
                    docs.forEach { doc ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = AnsuColors.ObsidianSurface,
                            border = BorderStroke(1.dp, AnsuColors.SubtleBorder),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                StatusPill(text = doc.format.uppercase(), accent = Color(0xFF818CF8))
                                Spacer(modifier = Modifier.width(8.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(doc.name, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text("${doc.sizeBytes} bytes", style = MaterialTheme.typography.bodySmall)
                                }
                                IconButton(
                                    onClick = {
                                        scope.launch {
                                            val res = container.documentStudioEngine.saveToDownloads(doc.path)
                                            container.notifyUser(if (res.success) "Saved to Downloads/AnsuAI" else res.error ?: "Export failed")
                                        }
                                    },
                                    modifier = Modifier.size(30.dp)
                                ) {
                                    Icon(Icons.Rounded.Download, contentDescription = "Save to Downloads", tint = AnsuColors.ElectricCyan, modifier = Modifier.size(16.dp))
                                }
                                IconButton(
                                    onClick = {
                                        scope.launch {
                                            val intent = container.documentStudioEngine.createShareIntent(doc.path)
                                            if (intent != null) {
                                                runCatching { context.startActivity(Intent.createChooser(intent, "Share ${doc.name}")) }
                                            } else {
                                                container.notifyUser("Could not share document.")
                                            }
                                        }
                                    },
                                    modifier = Modifier.size(30.dp)
                                ) {
                                    Icon(Icons.Rounded.Share, contentDescription = "Share document", tint = AnsuColors.TextPrimary, modifier = Modifier.size(16.dp))
                                }
                                IconButton(
                                    onClick = { pendingDelete = doc },
                                    modifier = Modifier.size(30.dp)
                                ) {
                                    Icon(Icons.Rounded.Delete, contentDescription = "Delete document", tint = AnsuColors.SignalRose.copy(alpha = 0.85f), modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = refresh) { Text("Refresh", color = AnsuColors.ElectricCyan) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )

    pendingDelete?.let { doc ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            containerColor = AnsuColors.ObsidianElevated,
            title = { Text("Delete '${doc.name}'?") },
            text = { Text("This document will be permanently deleted from your device.") },
            confirmButton = {
                Button(
                    onClick = {
                        pendingDelete = null
                        scope.launch {
                            val res = container.documentStudioEngine.deleteDocument(doc.path)
                            container.notifyUser(if (res.success) "Deleted ${doc.name}" else res.error ?: "Delete failed")
                            refresh()
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = AnsuColors.SignalRose, contentColor = Color.White)
                ) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun WorkspaceFilesDialog(
    container: AppContainer,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var files by remember { mutableStateOf<List<WorkspaceFileInfo>>(emptyList()) }
    var previewTitle by remember { mutableStateOf<String?>(null) }
    var previewContent by remember { mutableStateOf<String?>(null) }

    val refresh: () -> Unit = {
        scope.launch {
            files = runCatching { container.fileManagerEngine.listFiles("") }.getOrDefault(emptyList())
        }
    }

    LaunchedEffect(Unit) { refresh() }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = AnsuColors.ObsidianElevated,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.FolderOpen, contentDescription = null, tint = Color(0xFF2DD4BF), modifier = Modifier.size(20.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(previewTitle ?: "Ansu Workspace Files")
            }
        },
        text = {
            if (previewContent != null) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = AnsuColors.ObsidianBg,
                        border = BorderStroke(1.dp, AnsuColors.SubtleBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = previewContent.orEmpty(),
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = FontFamily.Monospace,
                                color = AnsuColors.TextPrimary
                            ),
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }
            } else if (files.isEmpty()) {
                Text("Workspace is empty. Ask Ansu to create notes or files here.", style = MaterialTheme.typography.bodyMedium)
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 340.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    files.forEach { file ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = AnsuColors.ObsidianSurface,
                            border = BorderStroke(1.dp, AnsuColors.SubtleBorder),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = !file.isDirectory) {
                                    scope.launch {
                                        val res = container.fileManagerEngine.readFile(file.path)
                                        if (res.success) {
                                            previewTitle = file.name
                                            previewContent = res.output
                                        } else {
                                            container.notifyUser(res.error ?: "Could not read file")
                                        }
                                    }
                                }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    if (file.isDirectory) Icons.Rounded.Folder else Icons.Rounded.Description,
                                    contentDescription = null,
                                    tint = if (file.isDirectory) AnsuColors.ElectricCyan else Color(0xFF2DD4BF),
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(file.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        if (file.isDirectory) "Folder" else "${file.sizeBytes} bytes",
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                                if (!file.isDirectory) {
                                    IconButton(
                                        onClick = {
                                            scope.launch {
                                                val res = container.fileManagerEngine.saveToDownloads(file.path)
                                                container.notifyUser(if (res.success) "Saved to Downloads/AnsuAI" else res.error ?: "Export failed")
                                            }
                                        },
                                        modifier = Modifier.size(32.dp)
                                    ) {
                                        Icon(Icons.Rounded.Download, contentDescription = "Save to Downloads", tint = AnsuColors.ElectricCyan, modifier = Modifier.size(17.dp))
                                    }
                                }
                                IconButton(
                                    onClick = {
                                        scope.launch {
                                            val res = container.fileManagerEngine.deleteFile(file.path)
                                            if (res.success) {
                                                container.notifyUser("Deleted ${file.name}")
                                                refresh()
                                            } else {
                                                container.notifyUser(res.error ?: "Delete failed")
                                            }
                                        }
                                    },
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(Icons.Rounded.Delete, contentDescription = "Delete file", tint = AnsuColors.SignalRose.copy(alpha = 0.85f), modifier = Modifier.size(17.dp))
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (previewContent != null) {
                TextButton(onClick = {
                    previewTitle = null
                    previewContent = null
                }) { Text("Back", color = AnsuColors.ElectricCyan) }
            } else {
                TextButton(onClick = refresh) { Text("Refresh", color = AnsuColors.ElectricCyan) }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}

@Composable
private fun NewProjectDialog(
    onDismiss: () -> Unit,
    onCreate: (name: String, templateId: String) -> Unit
) {
    var name by remember { mutableStateOf("My Ansu App") }
    var selectedTemplate by remember { mutableStateOf(CodeTemplates.templates.first().id) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = AnsuColors.ObsidianElevated,
        title = { Text("New Studio Project") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Project name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Text("Starter Template", style = MaterialTheme.typography.labelLarge)
                CodeTemplates.templates.forEach { spec ->
                    val chosen = spec.id == selectedTemplate
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (chosen) AnsuColors.ElectricCyanDim else AnsuColors.ObsidianSurface,
                        border = BorderStroke(1.dp, if (chosen) AnsuColors.CyanBorder else AnsuColors.SubtleBorder),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { selectedTemplate = spec.id }
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    spec.displayName,
                                    style = MaterialTheme.typography.titleSmall.copy(
                                        color = if (chosen) AnsuColors.ElectricCyan else AnsuColors.TextPrimary,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                )
                                StatusPill(text = spec.entryFile, accent = AnsuColors.SignalMint)
                            }
                            Spacer(modifier = Modifier.height(3.dp))
                            Text(spec.description, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onCreate(name.trim().ifBlank { "My Ansu App" }, selectedTemplate) },
                colors = ButtonDefaults.buttonColors(containerColor = AnsuColors.ElectricCyan, contentColor = Color(0xFF04141A))
            ) { Text("Create & Run") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}
