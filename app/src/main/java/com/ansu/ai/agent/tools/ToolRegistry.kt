package com.ansu.ai.agent.tools

import com.ansu.ai.core.model.AgentEvent
import com.ansu.ai.core.model.AgentRole
import com.ansu.ai.core.model.AnnotationKind
import com.ansu.ai.core.model.BrowserController
import com.ansu.ai.core.model.CodeStudioController
import com.ansu.ai.core.model.DocumentController
import com.ansu.ai.core.model.FileManagerController
import com.ansu.ai.core.model.MainTab
import com.ansu.ai.core.model.MemoryItem
import com.ansu.ai.core.model.MemoryRepository
import com.ansu.ai.core.model.OverlayAnnotation
import com.ansu.ai.core.model.OverlayController
import com.ansu.ai.core.model.PhoneExecutor
import com.ansu.ai.core.model.ResearchResult
import com.ansu.ai.core.model.RiskLevel
import com.ansu.ai.core.model.ScreenCaptureProvider
import com.ansu.ai.core.model.ScreenController
import com.ansu.ai.core.model.ScreenSnapshot
import com.ansu.ai.core.model.ToolCallRequest
import com.ansu.ai.core.model.ToolDefinition
import com.ansu.ai.core.model.ToolExecutionResult
import com.ansu.ai.core.model.ToolHandler
import com.ansu.ai.core.model.UiNodeInfo
import com.ansu.ai.core.model.WorkflowMacro
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Central registry and dispatcher for Ansu AI's typed tools across every agent role:
 * `SCREEN`, `PHONE`, `BROWSER`, `CODER`, `DOCS`, `MEMORY`, `FILES`, and `ORCHESTRATOR`.
 *
 * Registers 68 real tools by default and supports registering custom [ToolHandler]s.
 */
class ToolRegistry(
    private val screenController: ScreenController? = null,
    private val phoneExecutor: PhoneExecutor? = null,
    private val browserController: BrowserController? = null,
    private val codeStudioController: CodeStudioController? = null,
    private val memoryRepository: MemoryRepository? = null,
    private val overlayController: OverlayController? = null,
    private val onEvent: ((AgentEvent) -> Unit)? = null,
    registerDefaults: Boolean = true,
    private val fileManagerController: FileManagerController? = null,
    private val screenCaptureProvider: ScreenCaptureProvider? = null,
    private val onActionSpeedChanged: ((Float) -> Unit)? = null,
    private val documentController: DocumentController? = null,
    private val webResearcher: (suspend (query: String, maxResults: Int) -> List<ResearchResult>)? = null
) {
    private val handlers = CopyOnWriteArrayList<ToolHandler>()
    @Volatile
    private var lastSnapshotNodes: List<UiNodeInfo> = emptyList()
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    init {
        if (registerDefaults) {
            register(ScreenToolHandler())
            register(OverlayToolHandler())
            register(PhoneToolHandler())
            register(BrowserToolHandler())
            register(CoderToolHandler())
            register(MemoryToolHandler())
            register(FileToolHandler())
            register(DocumentToolHandler())
        }
    }

    /**
     * Registers a [ToolHandler]. Newly registered handlers take precedence over earlier ones
     * for overlapping tool names, enabling clean overrides or extensions.
     */
    fun register(handler: ToolHandler) {
        handlers.add(0, handler)
    }

    /**
     * Returns all unique [ToolDefinition]s currently registered (latest registration wins).
     */
    fun allDefinitions(): List<ToolDefinition> {
        val seen = LinkedHashMap<String, ToolDefinition>()
        for (handler in handlers) {
            for (def in handler.definitions) {
                seen.putIfAbsent(def.name, def)
            }
        }
        return seen.values.toList()
    }

    fun findDefinition(toolName: String): ToolDefinition? {
        for (handler in handlers) {
            val match = handler.definitions.firstOrNull { it.name == toolName }
            if (match != null) return match
        }
        return null
    }

    fun definitionsForRole(role: AgentRole): List<ToolDefinition> =
        allDefinitions().filter { it.agentRole == role }

    /**
     * Dispatches [request] to the matching [ToolHandler], wrapping unexpected exceptions
     * into a failed [ToolExecutionResult]. Always rethrows [CancellationException].
     */
    suspend fun execute(request: ToolCallRequest): ToolExecutionResult {
        val handler = handlers.firstOrNull { it.canHandle(request.toolName) }
            ?: return ToolExecutionResult(
                callId = request.callId,
                toolName = request.toolName,
                success = false,
                error = "Unknown tool '${request.toolName}'."
            )

        return try {
            handler.execute(request)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            ToolExecutionResult(
                callId = request.callId,
                toolName = request.toolName,
                success = false,
                error = t.message?.takeIf { it.isNotBlank() } ?: "Tool '${request.toolName}' failed (${t.javaClass.simpleName})."
            )
        }
    }

    private fun parseArgs(argsJson: String): JsonObject {
        if (argsJson.isBlank()) return JsonObject(emptyMap())
        return runCatching { json.parseToJsonElement(argsJson).jsonObject }
            .getOrDefault(JsonObject(emptyMap()))
    }

    private fun JsonObject.str(key: String): String? =
        runCatching { this[key]?.jsonPrimitive?.content }.getOrNull()

    private fun JsonObject.intVal(key: String): Int? =
        runCatching { this[key]?.jsonPrimitive?.intOrNull ?: this[key]?.jsonPrimitive?.doubleOrNull?.toInt() }.getOrNull()

    private fun JsonObject.floatVal(key: String): Float? =
        runCatching { this[key]?.jsonPrimitive?.floatOrNull ?: this[key]?.jsonPrimitive?.doubleOrNull?.toFloat() }.getOrNull()

    private fun JsonObject.boolVal(key: String): Boolean? =
        runCatching { this[key]?.jsonPrimitive?.booleanOrNull }.getOrNull()

    private fun JsonObject.stringList(key: String): List<String> = runCatching {
        val el = this[key] ?: return emptyList()
        when (el) {
            is JsonArray -> el.mapNotNull { runCatching { it.jsonPrimitive.content }.getOrNull() }
            else -> el.jsonPrimitive.content.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        }
    }.getOrDefault(emptyList())

    private fun ok(call: ToolCallRequest, output: String, artifacts: Map<String, String> = emptyMap()) =
        ToolExecutionResult(call.callId, call.toolName, true, output = output, artifacts = artifacts)

    private fun fail(call: ToolCallRequest, error: String) =
        ToolExecutionResult(call.callId, call.toolName, false, error = error)

    private abstract class BaseHandler(override val definitions: List<ToolDefinition>) : ToolHandler {
        private val names = definitions.mapTo(HashSet()) { it.name }
        override fun canHandle(toolName: String): Boolean = toolName in names
    }

    // -------------------------------------------------------------------------
    // SCREEN tools (13)
    // -------------------------------------------------------------------------
    private inner class ScreenToolHandler : BaseHandler(SCREEN_DEFINITIONS) {
        override suspend fun execute(call: ToolCallRequest): ToolExecutionResult {
            val sc = screenController
                ?: return fail(call, "Screen control is not available yet. Enable Ansu Accessibility Service.")
            if (!sc.isConnected.value) {
                return fail(call, "Accessibility Service is not enabled. Open Setup to enable screen control.")
            }
            val args = parseArgs(call.argsJson)

            return when (call.toolName) {
                "read_screen" -> {
                    val includeShot = args.boolVal("include_screenshot") ?: false
                    val liveCapture = screenCaptureProvider
                    val freshLiveFrame = if (includeShot && liveCapture != null && liveCapture.isCapturing.value) {
                        val age = System.currentTimeMillis() - liveCapture.lastFrameTimestampMs.value
                        if (age in 0..5000L) liveCapture.latestFrameBase64.value else null
                    } else null

                    val snap = sc.captureSnapshot(includeScreenshot = includeShot && freshLiveFrame == null)
                        ?: return fail(call, "Could not capture the current screen.")
                    lastSnapshotNodes = snap.nodes
                    val summary = snap.summary.ifBlank {
                        buildString {
                            append("App: ${snap.packageName.ifBlank { "unknown" }}")
                            append(" (${snap.nodes.size} visible elements)")
                            snap.nodes.take(25).forEach { node ->
                                val label = node.text.ifBlank { node.contentDescription }
                                if (label.isNotBlank()) {
                                    append("\n[${node.index}] $label")
                                }
                            }
                        }
                    }
                    val hasShot = !freshLiveFrame.isNullOrBlank() || !snap.screenshotBase64.isNullOrBlank()
                    ok(
                        call,
                        output = summary,
                        artifacts = buildMap {
                            put("package", snap.packageName)
                            put("nodeCount", snap.nodes.size.toString())
                            if (hasShot) put("hasScreenshot", "true")
                            if (!freshLiveFrame.isNullOrBlank()) put("liveFrame", "true")
                        }
                    )
                }

                "tap" -> {
                    val x = args.floatVal("x") ?: return fail(call, "Missing 'x' coordinate.")
                    val y = args.floatVal("y") ?: return fail(call, "Missing 'y' coordinate.")
                    showCursorAndRipple(x, y, "Tap")
                    if (sc.tapAt(x, y)) ok(call, "Tapped at ($x, $y).")
                    else fail(call, "Failed to tap at ($x, $y).")
                }

                "long_press" -> {
                    val x = args.floatVal("x") ?: return fail(call, "Missing 'x' coordinate.")
                    val y = args.floatVal("y") ?: return fail(call, "Missing 'y' coordinate.")
                    val duration = args.intVal("duration_ms")?.toLong()?.coerceIn(200L, 3000L) ?: 650L
                    showCursorAndRipple(x, y, "Hold")
                    if (sc.longPressAt(x, y, duration)) ok(call, "Long-pressed at ($x, $y) for ${duration}ms.")
                    else fail(call, "Failed to long-press at ($x, $y).")
                }

                "swipe" -> {
                    val x1 = args.floatVal("x1") ?: return fail(call, "Missing 'x1'.")
                    val y1 = args.floatVal("y1") ?: return fail(call, "Missing 'y1'.")
                    val x2 = args.floatVal("x2") ?: return fail(call, "Missing 'x2'.")
                    val y2 = args.floatVal("y2") ?: return fail(call, "Missing 'y2'.")
                    val duration = args.intVal("duration_ms")?.toLong()?.coerceIn(100L, 2500L) ?: 350L
                    showCursorAndRipple(x1, y1, "Swipe", x2 = x2, y2 = y2)
                    if (sc.swipe(x1, y1, x2, y2, duration)) ok(call, "Swiped from ($x1,$y1) to ($x2,$y2).")
                    else fail(call, "Failed to perform swipe gesture.")
                }

                "scroll_screen" -> {
                    val direction = args.str("direction")?.lowercase()?.ifBlank { "down" } ?: "down"
                    if (sc.scroll(direction)) ok(call, "Scrolled $direction.")
                    else fail(call, "Could not scroll $direction on the current screen.")
                }

                "click_text" -> {
                    val query = args.str("text")?.trim()?.takeIf { it.isNotEmpty() }
                        ?: return fail(call, "Missing 'text' to click.")
                    val matches = sc.findNodes(query)
                    if (matches.isEmpty()) {
                        return fail(call, "Could not find anything matching '$query' on screen.")
                    }
                    val target = matches.firstOrNull {
                        it.text.equals(query, ignoreCase = true) ||
                            it.contentDescription.equals(query, ignoreCase = true)
                    } ?: matches.firstOrNull { it.isClickable } ?: matches.first()

                    showCursorAndRipple(target.centerX, target.centerY, query)
                    val tapped = sc.tapNode(target.index) || sc.tapAt(target.centerX, target.centerY)
                    if (tapped) ok(call, "Clicked '${target.text.ifBlank { target.contentDescription.ifBlank { query } }}'.")
                    else fail(call, "Found '$query' but failed to click it.")
                }

                "click_node" -> {
                    val index = args.intVal("index") ?: return fail(call, "Missing 'index'.")
                    val cachedNode = lastSnapshotNodes.firstOrNull { it.index == index }
                        ?: sc.currentSnapshot.value?.nodes?.firstOrNull { it.index == index }
                    if (cachedNode != null && (cachedNode.centerX > 0f || cachedNode.centerY > 0f)) {
                        showCursorAndRipple(
                            cachedNode.centerX,
                            cachedNode.centerY,
                            cachedNode.text.ifBlank { cachedNode.contentDescription.ifBlank { "Node $index" } }
                        )
                    }
                    if (sc.tapNode(index)) ok(call, "Clicked node [$index].")
                    else fail(call, "Failed to click node [$index].")
                }

                "type_text" -> {
                    val text = args.str("text") ?: return fail(call, "Missing 'text'.")
                    val nodeIndex = args.intVal("node_index")
                    val submit = args.boolVal("submit") ?: false
                    if (sc.typeText(text, nodeIndex, submit)) {
                        val suffix = if (submit) " and submitted" else ""
                        ok(call, "Typed text$suffix.")
                    } else {
                        fail(call, "Could not type into an editable field on screen.")
                    }
                }

                "click_first_video" -> {
                    val queryHint = args.str("query")?.trim().orEmpty()
                    val maxWaitMs = args.intVal("max_wait_ms")?.toLong()?.coerceIn(500L, 10_000L) ?: 5400L
                    val pollIntervalMs = 450L
                    val deadline = System.currentTimeMillis() + maxWaitMs
                    val queryTokens = queryHint.lowercase()
                        .split(Regex("\\s+"))
                        .filter { it.length >= 3 && it !in VIDEO_QUERY_STOP_WORDS }

                    var selected: UiNodeInfo? = null
                    while (true) {
                        val snap = sc.captureSnapshot(includeScreenshot = false)
                        if (snap != null && snap.nodes.isNotEmpty()) {
                            lastSnapshotNodes = snap.nodes
                            selected = findBestVideoResultNode(snap, queryTokens)
                            if (selected != null) break
                        }
                        val remaining = deadline - System.currentTimeMillis()
                        if (remaining <= 0L) break
                        kotlinx.coroutines.delay(remaining.coerceAtMost(pollIntervalMs))
                    }

                    val target = selected
                        ?: return fail(
                            call,
                            "Opened results, but could not find a playable video to tap yet. You can tap the video directly or try again once the page finishes loading."
                        )
                    val label = target.text.ifBlank { target.contentDescription }.take(60)
                    showCursorAndRipple(target.centerX, target.centerY, label.ifBlank { "Play video" })
                    val tapped = sc.tapNode(target.index) || sc.tapAt(target.centerX, target.centerY)
                    if (tapped) {
                        ok(
                            call,
                            "Playing '$label'.",
                            artifacts = mapOf("title" to label)
                        )
                    } else {
                        fail(call, "Found '$label' but failed to tap it.")
                    }
                }

                "press_back" -> globalAction(call, sc, "back", "Pressed Back.")
                "press_home" -> globalAction(call, sc, "home", "Went to Home screen.")
                "open_recents" -> globalAction(call, sc, "recents", "Opened recent apps.")
                "open_notifications" -> globalAction(call, sc, "notifications", "Opened notifications shade.")
                "lock_screen" -> globalAction(call, sc, "lock_screen", "Locked the screen.")
                else -> fail(call, "Unsupported screen tool '${call.toolName}'.")
            }
        }

        private suspend fun globalAction(
            call: ToolCallRequest,
            sc: ScreenController,
            action: String,
            successMsg: String
        ): ToolExecutionResult = if (sc.performGlobalAction(action)) ok(call, successMsg)
        else fail(call, "Failed to perform global action '$action'.")

        private fun showCursorAndRipple(
            x: Float,
            y: Float,
            label: String,
            x2: Float = 0f,
            y2: Float = 0f
        ) {
            val tag = UUID.randomUUID().toString().take(8)
            val shortLabel = label.take(24)
            val annotations = listOf(
                OverlayAnnotation(
                    id = "cur_$tag",
                    kind = AnnotationKind.CURSOR,
                    x = x,
                    y = y,
                    x2 = x2,
                    y2 = y2,
                    label = shortLabel,
                    durationMs = 1100L
                ),
                OverlayAnnotation(
                    id = "rip_$tag",
                    kind = AnnotationKind.RIPPLE,
                    x = x,
                    y = y,
                    label = shortLabel,
                    durationMs = 1000L
                )
            )
            onEvent?.invoke(AgentEvent.AnnotationRequested(annotations))
            val ov = overlayController
            if (ov != null && ov.isOverlayRunning.value) {
                ov.showAnnotations(annotations)
            }
        }
    }

    // -------------------------------------------------------------------------
    // OVERLAY / annotation & orchestrator config tools (5)
    // -------------------------------------------------------------------------
    private inner class OverlayToolHandler : BaseHandler(OVERLAY_DEFINITIONS) {
        override suspend fun execute(call: ToolCallRequest): ToolExecutionResult {
            val args = parseArgs(call.argsJson)

            // Config tools work even when the floating overlay is not currently running.
            when (call.toolName) {
                "configure_annotations" -> {
                    val textColor = args.str("text_color")?.trim()?.ifBlank { null }
                    val bgColor = args.str("bg_color")?.trim()?.ifBlank { null }
                    val accentColor = args.str("accent_color")?.trim()?.ifBlank { null }
                    if (textColor == null && bgColor == null && accentColor == null) {
                        return fail(call, "Specify at least one of 'text_color', 'bg_color', or 'accent_color'.")
                    }
                    onEvent?.invoke(
                        AgentEvent.AnnotationStyleChanged(
                            textColor = textColor,
                            bgColor = bgColor,
                            accentColor = accentColor
                        )
                    )
                    val artifacts = buildMap {
                        textColor?.let { put("text_color", it) }
                        bgColor?.let { put("bg_color", it) }
                        accentColor?.let { put("accent_color", it) }
                    }
                    return ok(call, "Updated annotation style: ${artifacts.entries.joinToString { "${it.key}=${it.value}" }}.", artifacts)
                }

                "set_action_speed" -> {
                    val raw = args.floatVal("speed")
                        ?: return fail(call, "Missing 'speed' number (0.5 to 2.0).")
                    val clamped = raw.coerceIn(0.5f, 2.0f)
                    onActionSpeedChanged?.invoke(clamped)
                    val formatted = "%.1f".format(clamped)
                    return ok(
                        call,
                        "Set action speed to ${formatted}x.",
                        mapOf("action_speed" to clamped.toString())
                    )
                }
            }

            val ov = overlayController
                ?: return fail(call, "Overlay controller is not available.")

            return when (call.toolName) {
                "annotate_screen" -> {
                    val label = args.str("label").orEmpty()
                    val kind = runCatching {
                        AnnotationKind.valueOf((args.str("kind") ?: "CIRCLE").uppercase())
                    }.getOrDefault(AnnotationKind.CIRCLE)
                    val color = args.str("color_hex")?.ifBlank { "#22D3EE" } ?: "#22D3EE"

                    var x = args.floatVal("x") ?: 0f
                    var y = args.floatVal("y") ?: 0f
                    var w = args.floatVal("width") ?: 140f
                    var h = args.floatVal("height") ?: 140f

                    val targetText = args.str("target_text")?.trim()
                    if (!targetText.isNullOrBlank() && x == 0f && y == 0f) {
                        val sc = screenController
                            ?: return fail(call, "Screen controller unavailable to locate '$targetText'.")
                        val node = sc.findNodes(targetText).firstOrNull()
                            ?: return fail(call, "Could not find '$targetText' on the current screen.")
                        if (kind == AnnotationKind.RECT) {
                            x = node.left.toFloat()
                            y = node.top.toFloat()
                        } else {
                            x = node.centerX
                            y = node.centerY
                        }
                        w = node.width.toFloat().coerceAtLeast(80f)
                        h = node.height.toFloat().coerceAtLeast(60f)
                    }

                    val ann = OverlayAnnotation(
                        id = "ann_${UUID.randomUUID().toString().take(8)}",
                        kind = kind,
                        x = x,
                        y = y,
                        width = w,
                        height = h,
                        x2 = args.floatVal("x2") ?: 0f,
                        y2 = args.floatVal("y2") ?: 0f,
                        label = label.ifBlank { targetText.orEmpty() },
                        colorHex = color,
                        durationMs = args.intVal("duration_ms")?.toLong()?.coerceIn(800L, 10000L) ?: 3000L
                    )
                    ov.showAnnotations(listOf(ann))
                    onEvent?.invoke(AgentEvent.AnnotationRequested(listOf(ann)))
                    ok(call, "Highlighted '${ann.label.ifBlank { "target" }}' on screen.")
                }

                "clear_annotations" -> {
                    ov.clearAnnotations()
                    onEvent?.invoke(AgentEvent.AnnotationCleared)
                    ok(call, "Cleared screen annotations.")
                }

                "toggle_floating_orb" -> {
                    val enable = args.boolVal("enabled") ?: !ov.isOverlayRunning.value
                    if (enable) {
                        val started = ov.startOverlay()
                        if (started) ok(call, "Floating Ansu orb enabled.")
                        else fail(call, "Could not start floating orb. Grant 'Display over other apps' permission in Setup.")
                    } else {
                        ov.stopOverlay()
                        ok(call, "Floating Ansu orb hidden.")
                    }
                }

                "minimize_assistant" -> {
                    val minimize = args.boolVal("minimized") ?: true
                    ov.setMinimized(minimize)
                    ok(
                        call,
                        if (minimize) "Minimized floating assistant to edge handle." else "Expanded floating assistant.",
                        mapOf("minimized" to minimize.toString())
                    )
                }

                else -> fail(call, "Unsupported overlay tool '${call.toolName}'.")
            }
        }
    }

    // -------------------------------------------------------------------------
    // PHONE tools (16)
    // -------------------------------------------------------------------------
    private inner class PhoneToolHandler : BaseHandler(PHONE_DEFINITIONS) {
        override suspend fun execute(call: ToolCallRequest): ToolExecutionResult {
            val pe = phoneExecutor ?: return fail(call, "Phone executor is not available.")
            val args = parseArgs(call.argsJson)

            return when (call.toolName) {
                "open_app" -> {
                    val app = args.str("app")?.trim()?.takeIf { it.isNotEmpty() }
                        ?: return fail(call, "Missing 'app' name or package.")
                    pe.openApp(app)
                }

                "list_apps" -> {
                    val query = args.str("query")?.trim()?.ifBlank { null }
                    val apps = pe.listInstalledApps(query)
                    if (apps.isEmpty()) {
                        ok(call, if (query != null) "No installed apps matched '$query'." else "No launcher apps found.")
                    } else {
                        val text = apps.take(40).joinToString("\n") { (name, pkg) -> "- $name ($pkg)" }
                        ok(call, "Installed apps (${apps.size}):\n$text")
                    }
                }

                "set_alarm" -> {
                    val hour = args.intVal("hour") ?: return fail(call, "Missing 'hour' (0-23).")
                    val minute = args.intVal("minute") ?: 0
                    val label = args.str("label")?.ifBlank { "Ansu Alarm" } ?: "Ansu Alarm"
                    pe.createAlarmOrTimer(label = label, hour = hour, minute = minute)
                }

                "set_timer" -> {
                    val seconds = args.intVal("duration_seconds")
                        ?: return fail(call, "Missing 'duration_seconds'.")
                    val label = args.str("label")?.ifBlank { "Ansu Timer" } ?: "Ansu Timer"
                    pe.createAlarmOrTimer(label = label, durationSeconds = seconds)
                }

                "set_flashlight" -> {
                    val enabled = args.boolVal("enabled") ?: return fail(call, "Missing 'enabled' boolean.")
                    pe.toggleFlashlight(enabled)
                }

                "get_battery" -> pe.getBatteryAndDeviceStatus()
                "get_device_info" -> pe.getBatteryAndDeviceStatus()

                "place_call" -> {
                    val number = args.str("number")?.trim()?.takeIf { it.isNotEmpty() }
                        ?: return fail(call, "Missing 'number'.")
                    val direct = args.boolVal("direct") ?: false
                    pe.placeCall(number, direct)
                }

                "compose_sms" -> {
                    val recipient = args.str("recipient")?.trim()?.takeIf { it.isNotEmpty() }
                        ?: return fail(call, "Missing 'recipient'.")
                    val body = args.str("body").orEmpty()
                    pe.composeSms(recipient, body)
                }

                "compose_email" -> {
                    val to = args.str("to")?.trim()?.takeIf { it.isNotEmpty() }
                        ?: return fail(call, "Missing 'to' email address.")
                    val subject = args.str("subject").orEmpty()
                    val body = args.str("body").orEmpty()
                    pe.composeEmail(to, subject, body)
                }

                "get_clipboard" -> pe.getClipboard()

                "set_clipboard" -> {
                    val text = args.str("text") ?: return fail(call, "Missing 'text'.")
                    pe.setClipboard(text)
                }

                "adjust_volume" -> {
                    val direction = args.str("direction")?.ifBlank { "up" } ?: "up"
                    val stream = args.str("stream")?.ifBlank { "media" } ?: "media"
                    pe.adjustVolume(direction, stream)
                }

                "open_url" -> {
                    val url = args.str("url")?.trim()?.takeIf { it.isNotEmpty() }
                        ?: return fail(call, "Missing 'url'.")
                    pe.openUrl(url)
                }

                "open_system_setting" -> {
                    val section = args.str("section")?.ifBlank { "settings" } ?: "settings"
                    pe.openSettings(section)
                }

                "share_text" -> {
                    val text = args.str("text")?.takeIf { it.isNotEmpty() }
                        ?: return fail(call, "Missing 'text'.")
                    pe.shareText(text, args.str("title"))
                }

                else -> fail(call, "Unsupported phone tool '${call.toolName}'.")
            }
        }
    }

    // -------------------------------------------------------------------------
    // BROWSER tools (8)
    // -------------------------------------------------------------------------
    private inner class BrowserToolHandler : BaseHandler(BROWSER_DEFINITIONS) {
        override suspend fun execute(call: ToolCallRequest): ToolExecutionResult {
            val args = parseArgs(call.argsJson)

            if (call.toolName == "web_research") {
                val query = args.str("query")?.trim()?.takeIf { it.isNotEmpty() }
                    ?: return fail(call, "Missing research 'query'.")
                val maxResults = args.intVal("max_results")?.coerceIn(1, 10) ?: 5
                val researcher = webResearcher
                if (researcher == null) {
                    val bc = browserController
                        ?: return fail(call, "Web research is not available.")
                    onEvent?.invoke(AgentEvent.NavigateTab(MainTab.BROWSER))
                    val state = bc.searchWeb(query)
                    return if (state.error != null) fail(call, state.error.orEmpty())
                    else ok(call, "Searched the web for '$query' (${state.url}).", mapOf("url" to state.url))
                }
                val results = researcher.invoke(query, maxResults)
                if (results.isEmpty()) {
                    return ok(call, "No web research results found for '$query'.")
                }
                val formatted = results.mapIndexed { idx, r ->
                    buildString {
                        append("${idx + 1}. ${r.title}")
                        if (r.url.isNotBlank()) append("\n   ${r.url}")
                        if (r.snippet.isNotBlank()) append("\n   ${r.snippet.take(220)}")
                    }
                }.joinToString("\n\n")
                return ok(call, "Research results for '$query':\n\n$formatted", mapOf("count" to results.size.toString()))
            }

            val bc = browserController ?: return fail(call, "Built-in browser is not available.")

            return when (call.toolName) {
                "browser_navigate" -> {
                    val url = args.str("url")?.trim()?.takeIf { it.isNotEmpty() }
                        ?: return fail(call, "Missing 'url'.")
                    onEvent?.invoke(AgentEvent.NavigateTab(MainTab.BROWSER))
                    val state = bc.navigate(url)
                    if (state.error != null) fail(call, state.error.orEmpty())
                    else ok(call, "Opened ${state.url.ifBlank { url }} (${state.title.ifBlank { "loading" }}).", mapOf("url" to state.url))
                }

                "browser_search" -> {
                    val query = args.str("query")?.trim()?.takeIf { it.isNotEmpty() }
                        ?: return fail(call, "Missing 'query'.")
                    onEvent?.invoke(AgentEvent.NavigateTab(MainTab.BROWSER))
                    val state = bc.searchWeb(query)
                    if (state.error != null) fail(call, state.error.orEmpty())
                    else ok(call, "Searched the web for '$query' (${state.url}).", mapOf("url" to state.url))
                }

                "browser_read_page" -> {
                    val maxChars = args.intVal("max_chars")?.coerceIn(500, 16000) ?: 5000
                    val state = bc.extractPage(maxChars)
                    if (state.error != null) return fail(call, state.error.orEmpty())
                    val text = buildString {
                        append("Title: ${state.title.ifBlank { "(untitled)" }}\n")
                        append("URL: ${state.url}\n")
                        if (state.elements.isNotEmpty()) {
                            append("Interactive elements:\n")
                            state.elements.take(20).forEach { el ->
                                val label = el.text.ifBlank { el.placeholder.ifBlank { el.href } }
                                append("[${el.index}] <${el.tag}> $label\n")
                            }
                        }
                        if (state.pageText.isNotBlank()) {
                            append("\nContent:\n${state.pageText.take(maxChars)}")
                        }
                    }
                    ok(call, text)
                }

                "browser_click" -> {
                    val index = args.intVal("index") ?: return fail(call, "Missing element 'index'.")
                    bc.clickElement(index)
                }

                "browser_type" -> {
                    val index = args.intVal("index") ?: return fail(call, "Missing element 'index'.")
                    val text = args.str("text") ?: return fail(call, "Missing 'text'.")
                    val submit = args.boolVal("submit") ?: false
                    bc.fillElement(index, text, submit)
                }

                "browser_scroll" -> {
                    val direction = args.str("direction")?.ifBlank { "down" } ?: "down"
                    val amount = args.intVal("amount")?.coerceIn(100, 2000) ?: 600
                    bc.scrollPage(direction, amount)
                }

                "browser_back" -> {
                    val state = bc.goBack()
                    ok(call, "Navigated back to ${state.url.ifBlank { "previous page" }}.")
                }

                else -> fail(call, "Unsupported browser tool '${call.toolName}'.")
            }
        }
    }

    // -------------------------------------------------------------------------
    // CODER / Code Studio tools (7)
    // -------------------------------------------------------------------------
    private inner class CoderToolHandler : BaseHandler(CODER_DEFINITIONS) {
        override suspend fun execute(call: ToolCallRequest): ToolExecutionResult {
            val cs = codeStudioController ?: return fail(call, "Code Studio is not available.")
            val args = parseArgs(call.argsJson)

            return when (call.toolName) {
                "studio_list_projects" -> {
                    cs.refreshProjects()
                    val list = cs.projects.value
                    if (list.isEmpty()) ok(call, "No Code Studio projects yet.")
                    else {
                        val lines = list.joinToString("\n") { "- ${it.name} (${it.templateType}) [id: ${it.id}]" }
                        ok(call, "Code Studio projects (${list.size}):\n$lines")
                    }
                }

                "studio_create_project" -> {
                    val name = args.str("name")?.trim()?.takeIf { it.isNotEmpty() }
                        ?: return fail(call, "Missing project 'name'.")
                    val template = args.str("template_type")?.trim()?.lowercase()?.ifBlank { "webapp" } ?: "webapp"
                    val desc = args.str("description").orEmpty()
                    val project = cs.createProject(name, template, desc)
                    val starters = cs.generateStarterFiles(template, name)
                    if (starters.isNotEmpty() && cs.activeFiles.value.isEmpty()) {
                        for ((path, content) in starters) {
                            cs.writeFile(project.id, path, content)
                        }
                    }
                    ok(
                        call,
                        "Created Code Studio project '${project.name}' (${project.templateType}) [id: ${project.id}].",
                        mapOf("projectId" to project.id, "tab" to MainTab.STUDIO.name)
                    )
                }

                "studio_write_file" -> {
                    val projectId = args.str("project_id") ?: cs.activeProject.value?.id
                        ?: return fail(call, "No active project and missing 'project_id'.")
                    val path = args.str("path")?.trim()?.takeIf { it.isNotEmpty() }
                        ?: return fail(call, "Missing file 'path'.")
                    val content = args.str("content") ?: return fail(call, "Missing file 'content'.")
                    val saved = cs.writeFile(projectId, path, content, args.str("language"))
                    ok(call, "Saved '${saved.path}' (${saved.content.length} chars) in project $projectId.")
                }

                "studio_read_file" -> {
                    val projectId = args.str("project_id") ?: cs.activeProject.value?.id
                        ?: return fail(call, "No active project and missing 'project_id'.")
                    val path = args.str("path")?.trim()?.takeIf { it.isNotEmpty() }
                        ?: return fail(call, "Missing file 'path'.")
                    val file = cs.readFile(projectId, path)
                        ?: return fail(call, "File '$path' not found in project $projectId.")
                    ok(call, "File ${file.path} (${file.language}):\n${file.content}")
                }

                "studio_delete_file" -> {
                    val projectId = args.str("project_id") ?: cs.activeProject.value?.id
                        ?: return fail(call, "No active project and missing 'project_id'.")
                    val path = args.str("path")?.trim()?.takeIf { it.isNotEmpty() }
                        ?: return fail(call, "Missing file 'path'.")
                    val deleted = cs.deleteFile(projectId, path)
                    if (deleted) ok(call, "Deleted '$path'.")
                    else fail(call, "File '$path' could not be deleted or was not found.")
                }

                "studio_open_preview" -> {
                    val projectId = args.str("project_id") ?: cs.activeProject.value?.id
                        ?: return fail(call, "No active project to preview.")
                    cs.openProject(projectId)
                    val html = cs.buildPreviewHtml(projectId)
                    onEvent?.invoke(AgentEvent.NavigateTab(MainTab.STUDIO))
                    ok(
                        call,
                        "Opened live preview for project $projectId (${html.length} bytes HTML).",
                        mapOf("projectId" to projectId, "tab" to MainTab.STUDIO.name)
                    )
                }

                "studio_export_zip" -> {
                    val projectId = args.str("project_id") ?: cs.activeProject.value?.id
                        ?: return fail(call, "No active project to export.")
                    cs.exportProjectZip(projectId)
                }

                else -> fail(call, "Unsupported coder tool '${call.toolName}'.")
            }
        }
    }

    // -------------------------------------------------------------------------
    // MEMORY & MACRO tools (6)
    // -------------------------------------------------------------------------
    private inner class MemoryToolHandler : BaseHandler(MEMORY_DEFINITIONS) {
        override suspend fun execute(call: ToolCallRequest): ToolExecutionResult {
            val mr = memoryRepository ?: return fail(call, "Memory storage is not available.")
            val args = parseArgs(call.argsJson)

            return when (call.toolName) {
                "memory_save" -> {
                    val content = args.str("content")?.trim()?.takeIf { it.isNotEmpty() }
                        ?: return fail(call, "Missing 'content' to remember.")
                    val category = args.str("category")?.trim()?.ifBlank { "general" } ?: "general"
                    val tags = args.stringList("tags")
                    val pinned = args.boolVal("pinned") ?: false
                    val saved = mr.saveMemory(
                        MemoryItem(
                            id = "mem_${UUID.randomUUID().toString().replace("-", "").take(12)}",
                            category = category,
                            content = content,
                            tags = tags,
                            pinned = pinned
                        )
                    )
                    ok(call, "Remembered: \"${saved.content}\" [${saved.category}] (id: ${saved.id}).")
                }

                "memory_search" -> {
                    val query = args.str("query")?.trim()?.takeIf { it.isNotEmpty() }
                        ?: return fail(call, "Missing 'query'.")
                    val limit = args.intVal("limit")?.coerceIn(1, 25) ?: 8
                    val items = mr.searchMemories(query, limit)
                    if (items.isEmpty()) ok(call, "No saved memories matched '$query'.")
                    else {
                        val lines = items.joinToString("\n") { "- [${it.category}] ${it.content} (id: ${it.id})" }
                        ok(call, "Found ${items.size} memory item(s):\n$lines")
                    }
                }

                "memory_list" -> {
                    val items = mr.observeMemories().first()
                    if (items.isEmpty()) ok(call, "You don't have any saved memories yet.")
                    else {
                        val lines = items.take(25).joinToString("\n") {
                            val pin = if (it.pinned) "📌 " else ""
                            "- $pin[${it.category}] ${it.content} (id: ${it.id})"
                        }
                        ok(call, "Saved memories (${items.size}):\n$lines")
                    }
                }

                "memory_delete" -> {
                    val id = args.str("id")?.trim()?.takeIf { it.isNotEmpty() }
                        ?: return fail(call, "Missing memory 'id'.")
                    mr.deleteMemory(id)
                    ok(call, "Deleted memory '$id'.")
                }

                "macro_save" -> {
                    val name = args.str("name")?.trim()?.takeIf { it.isNotEmpty() }
                        ?: return fail(call, "Missing macro 'name'.")
                    val phrase = args.str("trigger_phrase")?.trim()?.takeIf { it.isNotEmpty() }
                        ?: return fail(call, "Missing 'trigger_phrase'.")
                    val stepsJson = args.str("steps_json")?.ifBlank { "[]" } ?: "[]"
                    val macro = WorkflowMacro(
                        id = "mac_${UUID.randomUUID().toString().replace("-", "").take(12)}",
                        name = name,
                        triggerPhrase = phrase,
                        stepsJson = stepsJson
                    )
                    mr.saveMacro(macro)
                    ok(call, "Saved macro '${macro.name}' triggered by \"$phrase\".")
                }

                "macro_list" -> {
                    val macros = mr.observeMacros().first()
                    if (macros.isEmpty()) ok(call, "No workflow macros saved yet.")
                    else {
                        val lines = macros.joinToString("\n") { "- ${it.name}: \"${it.triggerPhrase}\" (used ${it.useCount}x)" }
                        ok(call, "Saved macros (${macros.size}):\n$lines")
                    }
                }

                else -> fail(call, "Unsupported memory tool '${call.toolName}'.")
            }
        }
    }

    // -------------------------------------------------------------------------
    // FILES / workspace tools (6)
    // -------------------------------------------------------------------------
    private inner class FileToolHandler : BaseHandler(FILE_DEFINITIONS) {
        override suspend fun execute(call: ToolCallRequest): ToolExecutionResult {
            val fm = fileManagerController ?: return fail(call, "File manager is not available.")
            val args = parseArgs(call.argsJson)

            return when (call.toolName) {
                "file_list" -> {
                    val path = args.str("path").orEmpty().trim()
                    val files = fm.listFiles(path)
                    if (files.isEmpty()) {
                        ok(call, if (path.isBlank()) "Workspace is empty." else "Folder '$path' is empty.")
                    } else {
                        val lines = files.take(60).joinToString("\n") { f ->
                            val marker = if (f.isDirectory) "[DIR] " else ""
                            val size = if (f.isDirectory) "" else " (${f.sizeBytes} B)"
                            "- $marker${f.path}$size"
                        }
                        ok(call, "Files (${files.size}):\n$lines")
                    }
                }

                "file_read" -> {
                    val path = args.str("path")?.trim()?.takeIf { it.isNotEmpty() }
                        ?: return fail(call, "Missing file 'path'.")
                    fm.readFile(path)
                }

                "file_write" -> {
                    val path = args.str("path")?.trim()?.takeIf { it.isNotEmpty() }
                        ?: return fail(call, "Missing file 'path'.")
                    val content = args.str("content") ?: return fail(call, "Missing file 'content'.")
                    fm.writeFile(path, content)
                }

                "file_delete" -> {
                    val path = args.str("path")?.trim()?.takeIf { it.isNotEmpty() }
                        ?: return fail(call, "Missing file 'path'.")
                    fm.deleteFile(path)
                }

                "file_mkdir" -> {
                    val path = args.str("path")?.trim()?.takeIf { it.isNotEmpty() }
                        ?: return fail(call, "Missing folder 'path'.")
                    fm.createDirectory(path)
                }

                "file_search" -> {
                    val query = args.str("query")?.trim()?.takeIf { it.isNotEmpty() }
                        ?: return fail(call, "Missing search 'query'.")
                    val matches = fm.searchFiles(query)
                    if (matches.isEmpty()) {
                        ok(call, "No workspace files matched '$query'.")
                    } else {
                        val lines = matches.take(50).joinToString("\n") { f ->
                            val marker = if (f.isDirectory) "[DIR] " else ""
                            "- $marker${f.path}"
                        }
                        ok(call, "Found ${matches.size} match(es) for '$query':\n$lines")
                    }
                }

                "file_search_downloads" -> {
                    val query = args.str("query")?.trim().orEmpty()
                    val maxResults = args.intVal("max_results")?.coerceIn(1, 50) ?: 20
                    val matches = fm.searchDownloads(query, maxResults)
                    if (matches.isEmpty()) {
                        ok(call, if (query.isBlank()) "No downloaded files found." else "No downloaded files matched '$query'.")
                    } else {
                        ok(call, "Downloaded files (${matches.size}):\n" + matches.joinToString("\n") { "- $it" })
                    }
                }

                else -> fail(call, "Unsupported file tool '${call.toolName}'.")
            }
        }
    }

    // -------------------------------------------------------------------------
    // DOCS / Office document & presentation tools (5)
    // -------------------------------------------------------------------------
    private inner class DocumentToolHandler : BaseHandler(DOC_DEFINITIONS) {
        override suspend fun execute(call: ToolCallRequest): ToolExecutionResult {
            val dc = documentController ?: return fail(call, "Document Studio is not available.")
            val args = parseArgs(call.argsJson)

            return when (call.toolName) {
                "doc_create_document" -> {
                    val title = args.str("title")?.trim()?.takeIf { it.isNotEmpty() }
                        ?: return fail(call, "Missing document 'title'.")
                    val content = args.str("content").orEmpty()
                    val format = args.str("format")?.trim()?.lowercase()?.ifBlank { "docx" } ?: "docx"
                    dc.createDocument(title, content, format)
                }

                "doc_create_spreadsheet" -> {
                    val title = args.str("title")?.trim()?.takeIf { it.isNotEmpty() }
                        ?: return fail(call, "Missing spreadsheet 'title'.")
                    val headers = args.stringList("headers").ifEmpty { listOf("Item", "Value", "Notes") }
                    val rows = parseSpreadsheetRows(args["rows"])
                    val format = args.str("format")?.trim()?.lowercase()?.ifBlank { "xlsx" } ?: "xlsx"
                    dc.createSpreadsheet(title, headers, rows, format)
                }

                "doc_create_presentation" -> {
                    val title = args.str("title")?.trim()?.takeIf { it.isNotEmpty() }
                        ?: return fail(call, "Missing presentation 'title'.")
                    val slides = parsePresentationSlides(title, args["slides"])
                    dc.createPresentation(title, slides)
                }

                "doc_list" -> {
                    val docs = dc.listDocuments()
                    if (docs.isEmpty()) {
                        ok(call, "No generated documents yet.")
                    } else {
                        val lines = docs.take(50).joinToString("\n") { d ->
                            "- ${d.name} [${d.format.uppercase()}] (${d.sizeBytes} B) — ${d.path}"
                        }
                        ok(call, "Documents (${docs.size}):\n$lines")
                    }
                }

                "doc_delete" -> {
                    val path = args.str("path")?.trim()?.takeIf { it.isNotEmpty() }
                        ?: return fail(call, "Missing document 'path'.")
                    dc.deleteDocument(path)
                }

                else -> fail(call, "Unsupported document tool '${call.toolName}'.")
            }
        }

        private fun parseSpreadsheetRows(element: kotlinx.serialization.json.JsonElement?): List<List<String>> {
            if (element == null) return emptyList()
            return when (element) {
                is JsonArray -> element.mapNotNull { rowEl ->
                    when (rowEl) {
                        is JsonArray -> rowEl.map { runCatching { it.jsonPrimitive.content }.getOrDefault("") }
                        else -> runCatching {
                            rowEl.jsonPrimitive.content.split("|", ",").map { it.trim() }
                        }.getOrNull()
                    }
                }
                else -> runCatching {
                    val raw = element.jsonPrimitive.content.trim()
                    if (raw.startsWith("[")) {
                        val parsed = json.parseToJsonElement(raw).jsonArray
                        parsed.map { row ->
                            when (row) {
                                is JsonArray -> row.map { runCatching { it.jsonPrimitive.content }.getOrDefault("") }
                                else -> row.jsonPrimitive.content.split("|", ",").map { it.trim() }
                            }
                        }
                    } else {
                        raw.lines().filter { it.isNotBlank() }.map { line ->
                            val delim = if (line.contains("|")) "|" else ","
                            line.split(delim).map { it.trim() }
                        }
                    }
                }.getOrDefault(emptyList())
            }
        }

        private fun parsePresentationSlides(
            deckTitle: String,
            element: kotlinx.serialization.json.JsonElement?
        ): List<Pair<String, List<String>>> {
            val defaultSlides = listOf(
                deckTitle to listOf("Overview", "Key goals and scope", "Summary"),
                "Highlights" to listOf("Main takeaway 1", "Main takeaway 2", "Next steps")
            )
            if (element == null) return defaultSlides
            return runCatching {
                val array = when (element) {
                    is JsonArray -> element
                    else -> {
                        val raw = element.jsonPrimitive.content.trim()
                        if (raw.startsWith("[")) json.parseToJsonElement(raw).jsonArray
                        else {
                            val parsed = raw.lines().filter { it.isNotBlank() }.map { line ->
                                val parts = line.split(":", limit = 2)
                                val st = parts[0].trim()
                                val bullets = if (parts.size > 1) {
                                    parts[1].split(";", ",").map { it.trim() }.filter { it.isNotEmpty() }
                                } else emptyList()
                                st to bullets
                            }
                            return parsed.ifEmpty { defaultSlides }
                        }
                    }
                }
                array.mapNotNull { item ->
                    val obj = runCatching { item.jsonObject }.getOrNull() ?: return@mapNotNull null
                    val sTitle = obj.str("title")?.trim().orEmpty().ifBlank { "Slide" }
                    val bullets = obj.stringList("bullets")
                    sTitle to bullets
                }.ifEmpty { defaultSlides }
            }.getOrDefault(defaultSlides)
        }
    }

    companion object {
        private fun schema(
            propertiesJson: String = "",
            required: List<String> = emptyList()
        ): String {
            val reqJson = if (required.isEmpty()) "" else {
                ""","required":[${required.joinToString(",") { "\"$it\"" }}]"""
            }
            return """{"type":"object","properties":{$propertiesJson}$reqJson}"""
        }

        val SCREEN_DEFINITIONS: List<ToolDefinition> = listOf(
            ToolDefinition(
                name = "read_screen",
                description = "Inspect the current Android screen accessibility tree and optionally capture a screenshot.",
                agentRole = AgentRole.SCREEN,
                riskLevel = RiskLevel.LOW,
                parametersJsonSchema = schema(
                    """"include_screenshot":{"type":"boolean","description":"Capture a scaled JPEG screenshot for vision models."}"""
                )
            ),
            ToolDefinition(
                name = "tap",
                description = "Tap at specific screen pixel coordinates.",
                agentRole = AgentRole.SCREEN,
                riskLevel = RiskLevel.MEDIUM,
                parametersJsonSchema = schema(
                    """"x":{"type":"number","description":"Horizontal pixel coordinate."},"y":{"type":"number","description":"Vertical pixel coordinate."}""",
                    required = listOf("x", "y")
                )
            ),
            ToolDefinition(
                name = "long_press",
                description = "Press and hold at specific screen pixel coordinates.",
                agentRole = AgentRole.SCREEN,
                riskLevel = RiskLevel.MEDIUM,
                parametersJsonSchema = schema(
                    """"x":{"type":"number","description":"Horizontal coordinate."},"y":{"type":"number","description":"Vertical coordinate."},"duration_ms":{"type":"integer","description":"Hold duration in milliseconds."}""",
                    required = listOf("x", "y")
                )
            ),
            ToolDefinition(
                name = "swipe",
                description = "Swipe from one point on the screen to another.",
                agentRole = AgentRole.SCREEN,
                riskLevel = RiskLevel.MEDIUM,
                parametersJsonSchema = schema(
                    """"x1":{"type":"number","description":"Start X."},"y1":{"type":"number","description":"Start Y."},"x2":{"type":"number","description":"End X."},"y2":{"type":"number","description":"End Y."},"duration_ms":{"type":"integer","description":"Swipe duration in ms."}""",
                    required = listOf("x1", "y1", "x2", "y2")
                )
            ),
            ToolDefinition(
                name = "scroll_screen",
                description = "Scroll the current screen in a direction (up, down, left, right).",
                agentRole = AgentRole.SCREEN,
                riskLevel = RiskLevel.LOW,
                parametersJsonSchema = schema(
                    """"direction":{"type":"string","enum":["up","down","left","right"],"description":"Direction to scroll."}""",
                    required = listOf("direction")
                )
            ),
            ToolDefinition(
                name = "click_text",
                description = "Find and click an on-screen element matching visible text or content description.",
                agentRole = AgentRole.SCREEN,
                riskLevel = RiskLevel.MEDIUM,
                parametersJsonSchema = schema(
                    """"text":{"type":"string","description":"Text or label of the button/element to click."}""",
                    required = listOf("text")
                )
            ),
            ToolDefinition(
                name = "click_node",
                description = "Click an element from the last screen snapshot by its numeric index.",
                agentRole = AgentRole.SCREEN,
                riskLevel = RiskLevel.MEDIUM,
                parametersJsonSchema = schema(
                    """"index":{"type":"integer","description":"Node index from read_screen."}""",
                    required = listOf("index")
                )
            ),
            ToolDefinition(
                name = "type_text",
                description = "Type text into the focused or indexed editable input field on screen.",
                agentRole = AgentRole.SCREEN,
                riskLevel = RiskLevel.MEDIUM,
                parametersJsonSchema = schema(
                    """"text":{"type":"string","description":"Text to enter."},"node_index":{"type":"integer","description":"Optional target input node index."},"submit":{"type":"boolean","description":"Submit/press enter after typing."}""",
                    required = listOf("text")
                )
            ),
            ToolDefinition(
                name = "press_back",
                description = "Press the Android system Back button.",
                agentRole = AgentRole.SCREEN,
                riskLevel = RiskLevel.LOW,
                parametersJsonSchema = schema()
            ),
            ToolDefinition(
                name = "press_home",
                description = "Go to the Android Home screen.",
                agentRole = AgentRole.SCREEN,
                riskLevel = RiskLevel.LOW,
                parametersJsonSchema = schema()
            ),
            ToolDefinition(
                name = "open_recents",
                description = "Open the Android recent apps switcher.",
                agentRole = AgentRole.SCREEN,
                riskLevel = RiskLevel.LOW,
                parametersJsonSchema = schema()
            ),
            ToolDefinition(
                name = "open_notifications",
                description = "Pull down the Android notification shade.",
                agentRole = AgentRole.SCREEN,
                riskLevel = RiskLevel.LOW,
                parametersJsonSchema = schema()
            ),
            ToolDefinition(
                name = "lock_screen",
                description = "Lock the Android device screen (API 28+).",
                agentRole = AgentRole.SCREEN,
                riskLevel = RiskLevel.MEDIUM,
                parametersJsonSchema = schema()
            ),
            ToolDefinition(
                name = "click_first_video",
                description = "Wait for video/song search results (e.g., YouTube) to load and tap the first playable video result.",
                agentRole = AgentRole.SCREEN,
                riskLevel = RiskLevel.LOW,
                parametersJsonSchema = schema(
                    """"query":{"type":"string","description":"Optional search keywords to prefer matching titles."},"max_wait_ms":{"type":"integer","description":"Max milliseconds to wait for results to appear (default 5400)."}"""
                )
            )
        )

        val OVERLAY_DEFINITIONS: List<ToolDefinition> = listOf(
            ToolDefinition(
                name = "annotate_screen",
                description = "Draw a visual highlight (circle, rect, arrow, label, ripple, cursor) on the floating overlay.",
                agentRole = AgentRole.ORCHESTRATOR,
                riskLevel = RiskLevel.LOW,
                parametersJsonSchema = schema(
                    """"kind":{"type":"string","enum":["CIRCLE","RECT","ARROW","LABEL","RIPPLE","CURSOR"],"description":"Annotation shape."},"target_text":{"type":"string","description":"Optional on-screen text to automatically locate."},"label":{"type":"string","description":"Caption to display."},"x":{"type":"number","description":"X position."},"y":{"type":"number","description":"Y position."},"width":{"type":"number","description":"Width."},"height":{"type":"number","description":"Height."},"x2":{"type":"number","description":"Arrow end X."},"y2":{"type":"number","description":"Arrow end Y."},"color_hex":{"type":"string","description":"Hex color like #22D3EE."},"duration_ms":{"type":"integer","description":"Duration in milliseconds."}"""
                )
            ),
            ToolDefinition(
                name = "clear_annotations",
                description = "Remove all visual annotations currently drawn on the floating overlay.",
                agentRole = AgentRole.ORCHESTRATOR,
                riskLevel = RiskLevel.LOW,
                parametersJsonSchema = schema()
            ),
            ToolDefinition(
                name = "toggle_floating_orb",
                description = "Show or hide the floating Ansu AI overlay orb.",
                agentRole = AgentRole.ORCHESTRATOR,
                riskLevel = RiskLevel.LOW,
                parametersJsonSchema = schema(
                    """"enabled":{"type":"boolean","description":"True to show the floating orb, false to hide it."}"""
                )
            ),
            ToolDefinition(
                name = "configure_annotations",
                description = "Customize the floating annotation pill text color, background color, or accent color.",
                agentRole = AgentRole.ORCHESTRATOR,
                riskLevel = RiskLevel.LOW,
                parametersJsonSchema = schema(
                    """"text_color":{"type":"string","description":"Hex color for annotation text, e.g. #E6FBFF."},"bg_color":{"type":"string","description":"Hex color for annotation pill background, e.g. #E60F1420."},"accent_color":{"type":"string","description":"Hex color for outlines, arrows, and cursor, e.g. #00E5FF."}"""
                )
            ),
            ToolDefinition(
                name = "set_action_speed",
                description = "Adjust how quickly Ansu performs taps, swipes, and pauses between screen steps (0.5x to 2.0x).",
                agentRole = AgentRole.ORCHESTRATOR,
                riskLevel = RiskLevel.LOW,
                parametersJsonSchema = schema(
                    """"speed":{"type":"number","description":"Speed multiplier between 0.5 (slow/watchable) and 2.0 (fast)."}""",
                    required = listOf("speed")
                )
            ),
            ToolDefinition(
                name = "minimize_assistant",
                description = "Collapse or expand the floating AI companion character to an edge-docked handle.",
                agentRole = AgentRole.ORCHESTRATOR,
                riskLevel = RiskLevel.LOW,
                parametersJsonSchema = schema(
                    """"minimized":{"type":"boolean","description":"True to minimize to edge handle, false to expand."}"""
                )
            )
        )

        val PHONE_DEFINITIONS: List<ToolDefinition> = listOf(
            ToolDefinition(
                name = "open_app",
                description = "Launch an installed Android app by name or package name.",
                agentRole = AgentRole.PHONE,
                riskLevel = RiskLevel.MEDIUM,
                parametersJsonSchema = schema(
                    """"app":{"type":"string","description":"App name (e.g. YouTube, WhatsApp) or package name."}""",
                    required = listOf("app")
                )
            ),
            ToolDefinition(
                name = "list_apps",
                description = "List installed launcher apps, optionally filtered by a search query.",
                agentRole = AgentRole.PHONE,
                riskLevel = RiskLevel.LOW,
                parametersJsonSchema = schema(
                    """"query":{"type":"string","description":"Optional filter text."}"""
                )
            ),
            ToolDefinition(
                name = "set_alarm",
                description = "Create an alarm in the Clock app.",
                agentRole = AgentRole.PHONE,
                riskLevel = RiskLevel.MEDIUM,
                parametersJsonSchema = schema(
                    """"hour":{"type":"integer","description":"Hour in 24-hour format (0-23)."},"minute":{"type":"integer","description":"Minute (0-59)."},"label":{"type":"string","description":"Alarm label."}""",
                    required = listOf("hour")
                )
            ),
            ToolDefinition(
                name = "set_timer",
                description = "Start a countdown timer in the Clock app.",
                agentRole = AgentRole.PHONE,
                riskLevel = RiskLevel.MEDIUM,
                parametersJsonSchema = schema(
                    """"duration_seconds":{"type":"integer","description":"Timer duration in seconds."},"label":{"type":"string","description":"Timer label."}""",
                    required = listOf("duration_seconds")
                )
            ),
            ToolDefinition(
                name = "set_flashlight",
                description = "Turn the device flashlight (torch) on or off.",
                agentRole = AgentRole.PHONE,
                riskLevel = RiskLevel.MEDIUM,
                parametersJsonSchema = schema(
                    """"enabled":{"type":"boolean","description":"True to turn on, false to turn off."}""",
                    required = listOf("enabled")
                )
            ),
            ToolDefinition(
                name = "get_battery",
                description = "Get battery percentage, charging status, and temperature.",
                agentRole = AgentRole.PHONE,
                riskLevel = RiskLevel.LOW,
                parametersJsonSchema = schema()
            ),
            ToolDefinition(
                name = "get_device_info",
                description = "Get current device status, model, Android version, and battery summary.",
                agentRole = AgentRole.PHONE,
                riskLevel = RiskLevel.LOW,
                parametersJsonSchema = schema()
            ),
            ToolDefinition(
                name = "place_call",
                description = "Open the dialer or place a direct phone call to a number.",
                agentRole = AgentRole.PHONE,
                riskLevel = RiskLevel.MEDIUM,
                parametersJsonSchema = schema(
                    """"number":{"type":"string","description":"Phone number to call."},"direct":{"type":"boolean","description":"True to call immediately (requires approval), false to open dialer."}""",
                    required = listOf("number")
                )
            ),
            ToolDefinition(
                name = "compose_sms",
                description = "Compose an SMS text message to a recipient.",
                agentRole = AgentRole.PHONE,
                riskLevel = RiskLevel.HIGH,
                parametersJsonSchema = schema(
                    """"recipient":{"type":"string","description":"Phone number or contact."},"body":{"type":"string","description":"Message body."}""",
                    required = listOf("recipient", "body")
                )
            ),
            ToolDefinition(
                name = "compose_email",
                description = "Compose an email draft in the user's email app.",
                agentRole = AgentRole.PHONE,
                riskLevel = RiskLevel.HIGH,
                parametersJsonSchema = schema(
                    """"to":{"type":"string","description":"Recipient email address."},"subject":{"type":"string","description":"Email subject."},"body":{"type":"string","description":"Email body."}""",
                    required = listOf("to")
                )
            ),
            ToolDefinition(
                name = "get_clipboard",
                description = "Read the current text stored in the device clipboard.",
                agentRole = AgentRole.PHONE,
                riskLevel = RiskLevel.LOW,
                parametersJsonSchema = schema()
            ),
            ToolDefinition(
                name = "set_clipboard",
                description = "Copy text to the device clipboard.",
                agentRole = AgentRole.PHONE,
                riskLevel = RiskLevel.MEDIUM,
                parametersJsonSchema = schema(
                    """"text":{"type":"string","description":"Text to copy."}""",
                    required = listOf("text")
                )
            ),
            ToolDefinition(
                name = "adjust_volume",
                description = "Adjust media, ring, or alarm volume (up, down, mute, unmute).",
                agentRole = AgentRole.PHONE,
                riskLevel = RiskLevel.MEDIUM,
                parametersJsonSchema = schema(
                    """"direction":{"type":"string","description":"up, down, mute, unmute, or percent."},"stream":{"type":"string","description":"media, ring, alarm, or notification."}""",
                    required = listOf("direction")
                )
            ),
            ToolDefinition(
                name = "open_url",
                description = "Open an external URL in the user's default browser.",
                agentRole = AgentRole.PHONE,
                riskLevel = RiskLevel.MEDIUM,
                parametersJsonSchema = schema(
                    """"url":{"type":"string","description":"Web URL to open."}""",
                    required = listOf("url")
                )
            ),
            ToolDefinition(
                name = "open_system_setting",
                description = "Open a specific Android Settings page (wifi, bluetooth, display, accessibility, overlay, etc.).",
                agentRole = AgentRole.PHONE,
                riskLevel = RiskLevel.MEDIUM,
                parametersJsonSchema = schema(
                    """"section":{"type":"string","description":"Settings section name."}""",
                    required = listOf("section")
                )
            ),
            ToolDefinition(
                name = "share_text",
                description = "Open the Android share sheet for a piece of text.",
                agentRole = AgentRole.PHONE,
                riskLevel = RiskLevel.MEDIUM,
                parametersJsonSchema = schema(
                    """"text":{"type":"string","description":"Text to share."},"title":{"type":"string","description":"Optional chooser title."}""",
                    required = listOf("text")
                )
            )
        )

        val BROWSER_DEFINITIONS: List<ToolDefinition> = listOf(
            ToolDefinition(
                name = "browser_navigate",
                description = "Open a URL inside the built-in Ansu browser tab.",
                agentRole = AgentRole.BROWSER,
                riskLevel = RiskLevel.LOW,
                parametersJsonSchema = schema(
                    """"url":{"type":"string","description":"URL or domain to navigate to."}""",
                    required = listOf("url")
                )
            ),
            ToolDefinition(
                name = "browser_search",
                description = "Search the web using the built-in Ansu browser.",
                agentRole = AgentRole.BROWSER,
                riskLevel = RiskLevel.LOW,
                parametersJsonSchema = schema(
                    """"query":{"type":"string","description":"Search query."}""",
                    required = listOf("query")
                )
            ),
            ToolDefinition(
                name = "web_research",
                description = "Search the web without opening a browser tab and return top titles, URLs, and snippets.",
                agentRole = AgentRole.BROWSER,
                riskLevel = RiskLevel.LOW,
                parametersJsonSchema = schema(
                    """"query":{"type":"string","description":"Research query."},"max_results":{"type":"integer","description":"Maximum results (1-10, default 5)."}""",
                    required = listOf("query")
                )
            ),
            ToolDefinition(
                name = "browser_read_page",
                description = "Extract readable text and interactive elements from the current browser page.",
                agentRole = AgentRole.BROWSER,
                riskLevel = RiskLevel.LOW,
                parametersJsonSchema = schema(
                    """"max_chars":{"type":"integer","description":"Maximum text length to return."}"""
                )
            ),
            ToolDefinition(
                name = "browser_click",
                description = "Click an interactive element in the built-in browser by index.",
                agentRole = AgentRole.BROWSER,
                riskLevel = RiskLevel.MEDIUM,
                parametersJsonSchema = schema(
                    """"index":{"type":"integer","description":"Element index from browser_read_page."}""",
                    required = listOf("index")
                )
            ),
            ToolDefinition(
                name = "browser_type",
                description = "Fill text into an input field in the built-in browser by index.",
                agentRole = AgentRole.BROWSER,
                riskLevel = RiskLevel.MEDIUM,
                parametersJsonSchema = schema(
                    """"index":{"type":"integer","description":"Element index."},"text":{"type":"string","description":"Text to enter."},"submit":{"type":"boolean","description":"Submit the form after filling."}""",
                    required = listOf("index", "text")
                )
            ),
            ToolDefinition(
                name = "browser_scroll",
                description = "Scroll the built-in browser page up or down.",
                agentRole = AgentRole.BROWSER,
                riskLevel = RiskLevel.LOW,
                parametersJsonSchema = schema(
                    """"direction":{"type":"string","enum":["up","down"],"description":"Scroll direction."},"amount":{"type":"integer","description":"Scroll pixels."}""",
                    required = listOf("direction")
                )
            ),
            ToolDefinition(
                name = "browser_back",
                description = "Navigate back in the built-in browser history.",
                agentRole = AgentRole.BROWSER,
                riskLevel = RiskLevel.LOW,
                parametersJsonSchema = schema()
            )
        )

        val CODER_DEFINITIONS: List<ToolDefinition> = listOf(
            ToolDefinition(
                name = "studio_list_projects",
                description = "List all projects saved in Code Studio.",
                agentRole = AgentRole.CODER,
                riskLevel = RiskLevel.LOW,
                parametersJsonSchema = schema()
            ),
            ToolDefinition(
                name = "studio_create_project",
                description = "Create a new multi-file web app project in Code Studio from a template.",
                agentRole = AgentRole.CODER,
                riskLevel = RiskLevel.LOW,
                parametersJsonSchema = schema(
                    """"name":{"type":"string","description":"Project display name."},"template_type":{"type":"string","description":"Template like calculator, todo, game, pomodoro, notes, portfolio, webapp."},"description":{"type":"string","description":"Short description of the app."}""",
                    required = listOf("name")
                )
            ),
            ToolDefinition(
                name = "studio_write_file",
                description = "Write or update a file inside a Code Studio project.",
                agentRole = AgentRole.CODER,
                riskLevel = RiskLevel.LOW,
                parametersJsonSchema = schema(
                    """"project_id":{"type":"string","description":"Optional project ID (defaults to active project)."},"path":{"type":"string","description":"Relative file path such as index.html or app.js."},"content":{"type":"string","description":"Full file content."},"language":{"type":"string","description":"Optional language hint."}""",
                    required = listOf("path", "content")
                )
            ),
            ToolDefinition(
                name = "studio_read_file",
                description = "Read a file from a Code Studio project.",
                agentRole = AgentRole.CODER,
                riskLevel = RiskLevel.LOW,
                parametersJsonSchema = schema(
                    """"project_id":{"type":"string","description":"Optional project ID (defaults to active project)."},"path":{"type":"string","description":"Relative file path."}""",
                    required = listOf("path")
                )
            ),
            ToolDefinition(
                name = "studio_delete_file",
                description = "Delete a file from a Code Studio project.",
                agentRole = AgentRole.CODER,
                riskLevel = RiskLevel.MEDIUM,
                parametersJsonSchema = schema(
                    """"project_id":{"type":"string","description":"Optional project ID."},"path":{"type":"string","description":"Relative file path."}""",
                    required = listOf("path")
                )
            ),
            ToolDefinition(
                name = "studio_open_preview",
                description = "Open the Code Studio tab and render a live preview of the project.",
                agentRole = AgentRole.CODER,
                riskLevel = RiskLevel.LOW,
                parametersJsonSchema = schema(
                    """"project_id":{"type":"string","description":"Optional project ID to preview."}"""
                )
            ),
            ToolDefinition(
                name = "studio_export_zip",
                description = "Export a Code Studio project as a shareable ZIP archive.",
                agentRole = AgentRole.CODER,
                riskLevel = RiskLevel.MEDIUM,
                parametersJsonSchema = schema(
                    """"project_id":{"type":"string","description":"Optional project ID to export."}"""
                )
            )
        )

        val MEMORY_DEFINITIONS: List<ToolDefinition> = listOf(
            ToolDefinition(
                name = "memory_save",
                description = "Save a fact, preference, or note into Ansu's long-term local memory.",
                agentRole = AgentRole.MEMORY,
                riskLevel = RiskLevel.LOW,
                parametersJsonSchema = schema(
                    """"content":{"type":"string","description":"Fact or preference to remember."},"category":{"type":"string","description":"Category such as preference, personal, work, general."},"tags":{"type":"array","items":{"type":"string"},"description":"Optional tags."},"pinned":{"type":"boolean","description":"Pin for priority recall."}""",
                    required = listOf("content")
                )
            ),
            ToolDefinition(
                name = "memory_search",
                description = "Search Ansu's saved local memories for relevant facts.",
                agentRole = AgentRole.MEMORY,
                riskLevel = RiskLevel.LOW,
                parametersJsonSchema = schema(
                    """"query":{"type":"string","description":"Search query."},"limit":{"type":"integer","description":"Maximum results."}""",
                    required = listOf("query")
                )
            ),
            ToolDefinition(
                name = "memory_list",
                description = "List all saved local memories.",
                agentRole = AgentRole.MEMORY,
                riskLevel = RiskLevel.LOW,
                parametersJsonSchema = schema()
            ),
            ToolDefinition(
                name = "memory_delete",
                description = "Delete a memory item by ID.",
                agentRole = AgentRole.MEMORY,
                riskLevel = RiskLevel.MEDIUM,
                parametersJsonSchema = schema(
                    """"id":{"type":"string","description":"Memory ID to delete."}""",
                    required = listOf("id")
                )
            ),
            ToolDefinition(
                name = "macro_save",
                description = "Save a reusable multi-step workflow macro.",
                agentRole = AgentRole.MEMORY,
                riskLevel = RiskLevel.LOW,
                parametersJsonSchema = schema(
                    """"name":{"type":"string","description":"Macro name."},"trigger_phrase":{"type":"string","description":"Phrase that triggers the macro."},"steps_json":{"type":"string","description":"JSON array of tool steps."}""",
                    required = listOf("name", "trigger_phrase")
                )
            ),
            ToolDefinition(
                name = "macro_list",
                description = "List all saved workflow macros.",
                agentRole = AgentRole.MEMORY,
                riskLevel = RiskLevel.LOW,
                parametersJsonSchema = schema()
            )
        )

        val FILE_DEFINITIONS: List<ToolDefinition> = listOf(
            ToolDefinition(
                name = "file_list",
                description = "List files and folders inside Ansu's sandboxed workspace directory.",
                agentRole = AgentRole.FILES,
                riskLevel = RiskLevel.LOW,
                parametersJsonSchema = schema(
                    """"path":{"type":"string","description":"Optional relative subdirectory path."}"""
                )
            ),
            ToolDefinition(
                name = "file_read",
                description = "Read UTF-8 contents of a file inside Ansu's workspace.",
                agentRole = AgentRole.FILES,
                riskLevel = RiskLevel.LOW,
                parametersJsonSchema = schema(
                    """"path":{"type":"string","description":"Relative file path inside workspace."}""",
                    required = listOf("path")
                )
            ),
            ToolDefinition(
                name = "file_write",
                description = "Create or overwrite a text file inside Ansu's workspace.",
                agentRole = AgentRole.FILES,
                riskLevel = RiskLevel.MEDIUM,
                parametersJsonSchema = schema(
                    """"path":{"type":"string","description":"Relative file path inside workspace."},"content":{"type":"string","description":"UTF-8 file content."}""",
                    required = listOf("path", "content")
                )
            ),
            ToolDefinition(
                name = "file_delete",
                description = "Permanently delete a file or folder inside Ansu's workspace (always requires confirmation).",
                agentRole = AgentRole.FILES,
                riskLevel = RiskLevel.HIGH,
                parametersJsonSchema = schema(
                    """"path":{"type":"string","description":"Relative file or folder path inside workspace."}""",
                    required = listOf("path")
                )
            ),
            ToolDefinition(
                name = "file_mkdir",
                description = "Create a new folder inside Ansu's workspace.",
                agentRole = AgentRole.FILES,
                riskLevel = RiskLevel.MEDIUM,
                parametersJsonSchema = schema(
                    """"path":{"type":"string","description":"Relative folder path to create."}""",
                    required = listOf("path")
                )
            ),
            ToolDefinition(
                name = "file_search",
                description = "Search workspace filenames and small text files for a query string.",
                agentRole = AgentRole.FILES,
                riskLevel = RiskLevel.LOW,
                parametersJsonSchema = schema(
                    """"query":{"type":"string","description":"Search query."}""",
                    required = listOf("query")
                )
            ),
            ToolDefinition(
                name = "file_search_downloads",
                description = "Search the user's Android Downloads folder (MediaStore on API 29+) for matching filenames.",
                agentRole = AgentRole.FILES,
                riskLevel = RiskLevel.LOW,
                parametersJsonSchema = schema(
                    """"query":{"type":"string","description":"Optional filename filter (blank lists recent downloads)."},"max_results":{"type":"integer","description":"Maximum results (1-50)."}"""
                )
            )
        )

        val DOC_DEFINITIONS: List<ToolDefinition> = listOf(
            ToolDefinition(
                name = "doc_create_document",
                description = "Generate a document (.docx, .pdf, .md, .html, or .txt) in Ansu's workspace.",
                agentRole = AgentRole.DOCS,
                riskLevel = RiskLevel.MEDIUM,
                parametersJsonSchema = schema(
                    """"title":{"type":"string","description":"Document title."},"content":{"type":"string","description":"Body content (supports # headings and - bullets)."},"format":{"type":"string","enum":["docx","pdf","md","html","txt"],"description":"Output format (default docx)."}""",
                    required = listOf("title", "content")
                )
            ),
            ToolDefinition(
                name = "doc_create_spreadsheet",
                description = "Generate a spreadsheet (.xlsx or .csv) in Ansu's workspace.",
                agentRole = AgentRole.DOCS,
                riskLevel = RiskLevel.MEDIUM,
                parametersJsonSchema = schema(
                    """"title":{"type":"string","description":"Spreadsheet title."},"headers":{"type":"array","items":{"type":"string"},"description":"Column headers."},"rows":{"type":"string","description":"JSON array of row arrays or newline-separated pipe/comma rows."},"format":{"type":"string","enum":["xlsx","csv"],"description":"Output format (default xlsx)."}""",
                    required = listOf("title", "headers")
                )
            ),
            ToolDefinition(
                name = "doc_create_presentation",
                description = "Generate a PowerPoint (.pptx) presentation deck in Ansu's workspace.",
                agentRole = AgentRole.DOCS,
                riskLevel = RiskLevel.MEDIUM,
                parametersJsonSchema = schema(
                    """"title":{"type":"string","description":"Deck title."},"slides":{"type":"string","description":"JSON array of {title, bullets} objects or lines formatted 'Slide Title: bullet 1; bullet 2'."}""",
                    required = listOf("title")
                )
            ),
            ToolDefinition(
                name = "doc_list",
                description = "List all generated documents, spreadsheets, and presentations.",
                agentRole = AgentRole.DOCS,
                riskLevel = RiskLevel.LOW,
                parametersJsonSchema = schema()
            ),
            ToolDefinition(
                name = "doc_delete",
                description = "Permanently delete a generated document (always requires confirmation).",
                agentRole = AgentRole.DOCS,
                riskLevel = RiskLevel.HIGH,
                parametersJsonSchema = schema(
                    """"path":{"type":"string","description":"Relative document path."}""",
                    required = listOf("path")
                )
            )
        )

        internal val VIDEO_QUERY_STOP_WORDS = setOf(
            "any", "some", "song", "songs", "music", "video", "videos", "play", "open",
            "youtube", "the", "and", "for", "trending", "latest", "new", "koi", "bhi", "gaana", "gana"
        )

        private val VIDEO_CHROME_LABELS = setOf(
            "youtube", "home", "shorts", "subscriptions", "library", "you", "history",
            "search", "search youtube", "voice search", "clear", "back", "navigate up",
            "more options", "more", "filter", "filters", "search filters", "all", "mixes",
            "music", "live", "gaming", "news", "watched", "recently uploaded", "cast",
            "notifications", "account", "sign in", "subscribe", "share", "download",
            "like", "dislike", "comment", "comments", "menu", "action menu", "close"
        )

        internal fun findBestVideoResultNode(
            snapshot: ScreenSnapshot,
            queryTokens: List<String>
        ): UiNodeInfo? {
            val h = snapshot.height
            val minTop = if (h > 0) (h * 0.13f).toInt() else 0
            val maxTop = if (h > 0) (h * 0.87f).toInt() else Int.MAX_VALUE

            val candidates = snapshot.nodes.mapNotNull { node ->
                if (node.isEditable || node.isPassword || node.isSensitive) return@mapNotNull null
                if (!node.isClickable && node.contentDescription.isBlank()) return@mapNotNull null
                if (node.width in 1 until 180 || node.height in 1 until 36) return@mapNotNull null
                if (node.top in 1 until minTop || node.top > maxTop) return@mapNotNull null

                val text = node.text.trim()
                val desc = node.contentDescription.trim()
                val label = (if (desc.length > text.length) desc else text)
                if (label.length < 6) return@mapNotNull null

                val lower = label.lowercase()
                if (lower in VIDEO_CHROME_LABELS) return@mapNotNull null
                if (lower.startsWith("sponsored") || lower.startsWith("ad ") || lower.contains("install app")) {
                    return@mapNotNull null
                }

                var score = 0
                if (node.isClickable) score += 20
                if (node.width >= 400) score += 15
                if (node.height >= 120) score += 15
                if (label.length >= 18) score += 15
                if (lower.contains("minute") || lower.contains("second") || lower.contains("views") || lower.contains("ago") || lower.contains("play video")) {
                    score += 30
                }
                val tokenHits = queryTokens.count { lower.contains(it) }
                score += tokenHits * 25
                // Require either query match, video metadata, or substantial clickable card size/title.
                val looksPlayable = score >= 45 || (node.isClickable && label.length >= 14 && node.width >= 300)
                if (!looksPlayable) return@mapNotNull null
                Triple(node, score, node.top)
            }

            return candidates
                .sortedWith(compareByDescending<Triple<UiNodeInfo, Int, Int>> { it.second }.thenBy { it.third })
                .firstOrNull()
                ?.first
        }
    }
}
