package com.ansu.ai.ui.screens

import android.annotation.SuppressLint
import android.webkit.WebView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.ansu.ai.di.AppContainer
import com.ansu.ai.ui.components.EmptyStatePanel
import com.ansu.ai.ui.components.StatusPill
import com.ansu.ai.ui.theme.AnsuColors
import kotlinx.coroutines.launch

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun BrowserScreen(
    container: AppContainer,
    modifier: Modifier = Modifier
) {
    val scope = rememberCoroutineScope()
    val browserState by container.browserEngine.state.collectAsState()
    val loadProgress by container.browserEngine.loadProgress.collectAsState()

    var addressText by remember { mutableStateOf(browserState.url.ifBlank { "https://duckduckgo.com" }) }
    var drawerOpen by remember { mutableStateOf(false) }
    var drawerTab by remember { mutableIntStateOf(0) } // 0 = Elements, 1 = Console

    LaunchedEffect(browserState.url) {
        if (browserState.url.isNotBlank()) {
            addressText = browserState.url
        }
    }

    val navigateToInput = {
        val raw = addressText.trim()
        if (raw.isNotEmpty()) {
            scope.launch {
                container.browserEngine.navigate(raw)
            }
        }
    }

    DisposableEffect(container.browserEngine) {
        onDispose {
            container.browserEngine.detachWebView()
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(AnsuColors.ObsidianBg)
    ) {
        // Address & navigation bar
        Surface(
            color = AnsuColors.ObsidianSurface,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    IconButton(
                        onClick = { scope.launch { container.browserEngine.goBack() } },
                        enabled = browserState.canGoBack,
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(
                            Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Back",
                            tint = if (browserState.canGoBack) AnsuColors.TextPrimary else AnsuColors.TextMuted,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    IconButton(
                        onClick = { scope.launch { container.browserEngine.goForward() } },
                        enabled = browserState.canGoForward,
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(
                            Icons.AutoMirrored.Rounded.ArrowForward,
                            contentDescription = "Forward",
                            tint = if (browserState.canGoForward) AnsuColors.TextPrimary else AnsuColors.TextMuted,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    OutlinedTextField(
                        value = addressText,
                        onValueChange = { addressText = it },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        placeholder = {
                            Text(
                                "Search DuckDuckGo or URL…",
                                style = MaterialTheme.typography.bodySmall,
                                color = AnsuColors.TextMuted
                            )
                        },
                        leadingIcon = {
                            Icon(
                                if (addressText.contains(".") && !addressText.contains(" ")) {
                                    Icons.Rounded.Language
                                } else {
                                    Icons.Rounded.Search
                                },
                                contentDescription = null,
                                tint = AnsuColors.ElectricCyan,
                                modifier = Modifier.size(16.dp)
                            )
                        },
                        textStyle = MaterialTheme.typography.bodyMedium.copy(color = AnsuColors.TextPrimary),
                        shape = RoundedCornerShape(14.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = AnsuColors.CyanBorder,
                            unfocusedBorderColor = AnsuColors.SubtleBorder,
                            focusedContainerColor = AnsuColors.ObsidianElevated,
                            unfocusedContainerColor = AnsuColors.ObsidianElevated,
                            cursorColor = AnsuColors.ElectricCyan
                        ),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions(onGo = { navigateToInput() })
                    )
                    IconButton(
                        onClick = { scope.launch { container.browserEngine.reload() } },
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(
                            Icons.Rounded.Refresh,
                            contentDescription = "Reload",
                            tint = AnsuColors.TextPrimary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        onClick = {
                            scope.launch {
                                val extracted = container.browserEngine.extractPage(maxChars = 6000)
                                val title = extracted.title.ifBlank { extracted.url.ifBlank { "current page" } }
                                val summaryPrompt = if (extracted.pageText.isNotBlank()) {
                                    "Summarize this webpage ($title):\n\n${extracted.pageText.take(3500)}"
                                } else {
                                    "Read and summarize the current browser page: ${extracted.url}"
                                }
                                container.submitPrompt(summaryPrompt, navigateToAssistant = true)
                            }
                        },
                        shape = RoundedCornerShape(50),
                        color = AnsuColors.NeuralVioletDim,
                        border = BorderStroke(1.dp, AnsuColors.VioletBorder)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Rounded.AutoAwesome,
                                contentDescription = null,
                                tint = AnsuColors.NeuralViolet,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            Text(
                                "Ask AI to Read",
                                style = MaterialTheme.typography.labelMedium.copy(color = Color(0xFFE4D8FF))
                            )
                        }
                    }

                    Surface(
                        onClick = {
                            drawerOpen = !drawerOpen
                            if (drawerOpen) {
                                scope.launch { container.browserEngine.extractPage(maxChars = 6000) }
                            }
                        },
                        shape = RoundedCornerShape(50),
                        color = if (drawerOpen) AnsuColors.ElectricCyanDim else AnsuColors.ObsidianElevated,
                        border = BorderStroke(
                            1.dp,
                            if (drawerOpen) AnsuColors.CyanBorder else AnsuColors.SubtleBorder
                        )
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Rounded.TouchApp,
                                contentDescription = null,
                                tint = AnsuColors.ElectricCyan,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            Text(
                                "Inspector (${browserState.elements.size}/${browserState.consoleLogs.size})",
                                style = MaterialTheme.typography.labelMedium.copy(color = AnsuColors.TextPrimary)
                            )
                        }
                    }
                }
            }
        }

        if (browserState.isLoading && loadProgress in 1..99) {
            LinearProgressIndicator(
                progress = { loadProgress / 100f },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.dp),
                color = AnsuColors.ElectricCyan,
                trackColor = AnsuColors.ObsidianSurface
            )
        } else {
            HorizontalDivider(color = AnsuColors.SubtleBorder)
        }

        if (!browserState.error.isNullOrBlank()) {
            Surface(
                color = AnsuColors.SignalRoseDim,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = browserState.error.orEmpty(),
                    style = MaterialTheme.typography.bodySmall.copy(color = AnsuColors.SignalRose),
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                )
            }
        }

        // Shared interactive WebView
        Box(modifier = Modifier.weight(1f)) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    WebView(ctx).also { webView ->
                        container.browserEngine.attachWebView(webView)
                        val startUrl = browserState.url.ifBlank { "https://duckduckgo.com" }
                        webView.loadUrl(startUrl)
                    }
                }
            )
        }

        // Toggleable Bottom Inspector Drawer (Elements + Console)
        AnimatedVisibility(
            visible = drawerOpen,
            enter = expandVertically(),
            exit = shrinkVertically()
        ) {
            Surface(
                color = AnsuColors.ObsidianSurface,
                border = BorderStroke(1.dp, AnsuColors.SubtleBorder),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 180.dp, max = 270.dp)
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TabRow(
                            selectedTabIndex = drawerTab,
                            containerColor = Color.Transparent,
                            contentColor = AnsuColors.ElectricCyan,
                            indicator = { positions ->
                                SecondaryIndicator(
                                    modifier = Modifier.tabIndicatorOffset(positions[drawerTab]),
                                    color = AnsuColors.ElectricCyan
                                )
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Tab(
                                selected = drawerTab == 0,
                                onClick = { drawerTab = 0 },
                                text = { Text("Elements (${browserState.elements.size})", style = MaterialTheme.typography.labelMedium) }
                            )
                            Tab(
                                selected = drawerTab == 1,
                                onClick = { drawerTab = 1 },
                                text = { Text("Console (${browserState.consoleLogs.size})", style = MaterialTheme.typography.labelMedium) }
                            )
                        }
                        if (drawerTab == 1 && browserState.consoleLogs.isNotEmpty()) {
                            IconButton(
                                onClick = { container.browserEngine.clearConsoleLogs() },
                                modifier = Modifier.size(34.dp)
                            ) {
                                Icon(Icons.Rounded.DeleteSweep, contentDescription = "Clear logs", tint = AnsuColors.TextMuted, modifier = Modifier.size(18.dp))
                            }
                        }
                        IconButton(
                            onClick = { drawerOpen = false },
                            modifier = Modifier.size(34.dp)
                        ) {
                            Icon(Icons.Rounded.Close, contentDescription = "Close inspector", tint = AnsuColors.TextSecondary, modifier = Modifier.size(18.dp))
                        }
                    }

                    if (drawerTab == 0) {
                        if (browserState.elements.isEmpty()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text("No elements indexed yet.", style = MaterialTheme.typography.bodySmall)
                                TextButton(onClick = { scope.launch { container.browserEngine.extractPage(6000) } }) {
                                    Text("Index Page", color = AnsuColors.ElectricCyan)
                                }
                            }
                        } else {
                            LazyColumn(
                                contentPadding = PaddingValues(10.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                items(browserState.elements, key = { "${it.index}_${it.tag}_${it.text}" }) { el ->
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = AnsuColors.ObsidianElevated,
                                        border = BorderStroke(1.dp, AnsuColors.SubtleBorder),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                scope.launch {
                                                    val res = container.browserEngine.clickElement(el.index)
                                                    container.notifyUser(if (res.success) "Clicked #${el.index}" else res.error ?: "Click failed")
                                                }
                                            }
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            StatusPill(text = "#${el.index} ${el.tag}", accent = AnsuColors.ElectricCyan)
                                            Text(
                                                text = el.text.ifBlank { el.placeholder.ifBlank { el.href.ifBlank { el.type } } },
                                                style = MaterialTheme.typography.bodySmall.copy(color = AnsuColors.TextPrimary),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    } else {
                        if (browserState.consoleLogs.isEmpty()) {
                            EmptyStatePanel(
                                icon = Icons.Rounded.Terminal,
                                title = "Console is clean",
                                subtitle = "JavaScript logs and errors from the page will appear here.",
                                modifier = Modifier.padding(vertical = 8.dp)
                            )
                        } else {
                            LazyColumn(
                                contentPadding = PaddingValues(10.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                items(browserState.consoleLogs) { log ->
                                    Text(
                                        text = log,
                                        style = MaterialTheme.typography.bodySmall.copy(
                                            fontFamily = FontFamily.Monospace,
                                            color = if (log.contains("ERROR", ignoreCase = true)) AnsuColors.SignalRose else AnsuColors.TextSecondary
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
