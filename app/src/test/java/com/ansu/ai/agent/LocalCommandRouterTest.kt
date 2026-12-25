package com.ansu.ai.agent.local

import com.ansu.ai.core.model.MainTab
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class LocalCommandRouterTest {

    private lateinit var router: LocalCommandRouter
    private val json = Json { ignoreUnknownKeys = true }

    @Before
    fun setUp() {
        router = LocalCommandRouter()
    }

    private fun argsOf(result: LocalRouteResult, index: Int = 0) =
        json.parseToJsonElement(result.toolCalls[index].argsJson).jsonObject

    @Test
    fun routesAppOpeningCommands() {
        val yt = router.route("open YouTube")
        assertEquals("open_app", yt.toolCalls.single().toolName)
        assertEquals("YouTube", argsOf(yt)["app"]?.jsonPrimitive?.content)

        val wa = router.route("launch WhatsApp")
        assertEquals("open_app", wa.toolCalls.single().toolName)
        assertEquals("WhatsApp", argsOf(wa)["app"]?.jsonPrimitive?.content)

        val settings = router.route("open Settings")
        assertEquals("open_app", settings.toolCalls.single().toolName)
        assertEquals("Settings", argsOf(settings)["app"]?.jsonPrimitive?.content)

        val wifi = router.route("open wifi settings")
        assertEquals("open_system_setting", wifi.toolCalls.single().toolName)
        assertEquals("wifi", argsOf(wifi)["section"]?.jsonPrimitive?.content)
    }

    @Test
    fun routesAlarmsTimersAndFlashlight() {
        val alarmAm = router.route("set alarm for 7:30 am")
        assertEquals("set_alarm", alarmAm.toolCalls.single().toolName)
        assertEquals(7, argsOf(alarmAm)["hour"]?.jsonPrimitive?.int)
        assertEquals(30, argsOf(alarmAm)["minute"]?.jsonPrimitive?.int)

        val alarmPm = router.route("set alarm for 6:15 pm")
        assertEquals(18, argsOf(alarmPm)["hour"]?.jsonPrimitive?.int)
        assertEquals(15, argsOf(alarmPm)["minute"]?.jsonPrimitive?.int)

        val timer = router.route("set timer for 5 minutes")
        assertEquals("set_timer", timer.toolCalls.single().toolName)
        assertEquals(300, argsOf(timer)["duration_seconds"]?.jsonPrimitive?.int)

        val timerSec = router.route("timer 90 seconds")
        assertEquals(90, argsOf(timerSec)["duration_seconds"]?.jsonPrimitive?.int)

        val torchOn = router.route("turn on flashlight")
        assertEquals("set_flashlight", torchOn.toolCalls.single().toolName)
        assertTrue(argsOf(torchOn)["enabled"]?.jsonPrimitive?.boolean == true)

        val torchOff = router.route("turn off torch")
        assertEquals("set_flashlight", torchOff.toolCalls.single().toolName)
        assertFalse(argsOf(torchOff)["enabled"]?.jsonPrimitive?.boolean == true)
    }

    @Test
    fun routesScreenActionsAndAnnotations() {
        assertEquals("read_screen", router.route("what's on my screen").toolCalls.single().toolName)
        assertEquals("press_back", router.route("go back").toolCalls.single().toolName)
        assertEquals("press_home", router.route("go home").toolCalls.single().toolName)
        assertEquals("open_recents", router.route("show recents").toolCalls.single().toolName)

        val scroll = router.route("scroll down")
        assertEquals("scroll_screen", scroll.toolCalls.single().toolName)
        assertEquals("down", argsOf(scroll)["direction"]?.jsonPrimitive?.content)

        val tap = router.route("tap Login")
        assertEquals("click_text", tap.toolCalls.single().toolName)
        assertEquals("Login", argsOf(tap)["text"]?.jsonPrimitive?.content)

        val type = router.route("type hello world")
        assertEquals("type_text", type.toolCalls.single().toolName)
        assertEquals("hello world", argsOf(type)["text"]?.jsonPrimitive?.content)

        val highlight = router.route("highlight Submit")
        assertEquals(listOf("read_screen", "annotate_screen"), highlight.toolCalls.map { it.toolName })
        assertEquals("Submit", argsOf(highlight, 1)["target_text"]?.jsonPrimitive?.content)
    }

    @Test
    fun routesWebBrowsingAndSearch() {
        val search = router.route("search for kotlin coroutines")
        assertEquals("browser_search", search.toolCalls.single().toolName)
        assertEquals("kotlin coroutines", argsOf(search)["query"]?.jsonPrimitive?.content)
        assertEquals(MainTab.BROWSER, search.suggestedTab)

        val google = router.route("google weather today")
        assertEquals("browser_search", google.toolCalls.single().toolName)
        assertEquals("weather today", argsOf(google)["query"]?.jsonPrimitive?.content)

        val nav = router.route("go to example.com")
        assertEquals("browser_navigate", nav.toolCalls.single().toolName)
        assertEquals("https://example.com", argsOf(nav)["url"]?.jsonPrimitive?.content)

        // Ensure non-URL "go to settings" is NOT routed to browser.
        val settings = router.route("go to home")
        assertEquals("press_home", settings.toolCalls.single().toolName)
    }

    @Test
    fun routesCodeStudioAppBuilder() {
        val calc = router.route("build a calculator app")
        assertEquals(listOf("studio_create_project", "studio_open_preview"), calc.toolCalls.map { it.toolName })
        assertEquals("calculator", argsOf(calc)["template_type"]?.jsonPrimitive?.content)
        assertEquals(MainTab.STUDIO, calc.suggestedTab)

        val todo = router.route("create a todo app")
        assertEquals("todo", argsOf(todo)["template_type"]?.jsonPrimitive?.content)

        val game = router.route("make a game")
        assertEquals("game", argsOf(game)["template_type"]?.jsonPrimitive?.content)

        val custom = router.route("create a web app called Portfolio")
        assertEquals("Portfolio", argsOf(custom)["name"]?.jsonPrimitive?.content)
    }

    @Test
    fun routesMemoryCommands() {
        val save = router.route("remember that my favorite color is cyan")
        assertEquals("memory_save", save.toolCalls.single().toolName)
        assertEquals("my favorite color is cyan", argsOf(save)["content"]?.jsonPrimitive?.content)
        assertEquals("preference", argsOf(save)["category"]?.jsonPrimitive?.content)

        val search = router.route("what do you remember about color")
        assertEquals("memory_search", search.toolCalls.single().toolName)
        assertEquals("color", argsOf(search)["query"]?.jsonPrimitive?.content)

        val list = router.route("list memories")
        assertEquals("memory_list", list.toolCalls.single().toolName)
        assertEquals(MainTab.MEMORY, list.suggestedTab)
    }

    @Test
    fun routesHighRiskCommsCommands() {
        val call = router.route("call 9876543210")
        assertEquals("place_call", call.toolCalls.single().toolName)
        assertEquals("9876543210", argsOf(call)["number"]?.jsonPrimitive?.content)
        assertTrue(argsOf(call)["direct"]?.jsonPrimitive?.boolean == true)

        val dial = router.route("dial 9876543210")
        assertEquals("place_call", dial.toolCalls.single().toolName)
        assertFalse(argsOf(dial)["direct"]?.jsonPrimitive?.boolean == true)

        val sms = router.route("sms 9876543210 running late")
        assertEquals("compose_sms", sms.toolCalls.single().toolName)
        assertEquals("9876543210", argsOf(sms)["recipient"]?.jsonPrimitive?.content)
        assertEquals("running late", argsOf(sms)["body"]?.jsonPrimitive?.content)

        val email = router.route("email alice@example.com Hello there")
        assertEquals("compose_email", email.toolCalls.single().toolName)
        assertEquals("alice@example.com", argsOf(email)["to"]?.jsonPrimitive?.content)
    }

    @Test
    fun routesOverlayBatteryVolumeHelpAndFallback() {
        val orbOn = router.route("start floating orb")
        assertEquals("toggle_floating_orb", orbOn.toolCalls.single().toolName)
        assertTrue(argsOf(orbOn)["enabled"]?.jsonPrimitive?.boolean == true)

        val orbOff = router.route("hide overlay")
        assertEquals("toggle_floating_orb", orbOff.toolCalls.single().toolName)
        assertFalse(argsOf(orbOff)["enabled"]?.jsonPrimitive?.boolean == true)

        assertEquals("get_battery", router.route("battery level").toolCalls.single().toolName)
        assertEquals("adjust_volume", router.route("volume up").toolCalls.single().toolName)

        val help = router.route("help")
        assertTrue(help.matched)
        assertTrue(help.toolCalls.isEmpty())

        val unknown = router.route("xyzzzy foobar baz")
        assertFalse(unknown.matched)
        assertTrue(unknown.toolCalls.isEmpty())
    }

    @Test
    fun routesFilesAnnotationStyleSpeedAndMultiAppChains() {
        // File manager
        assertEquals("file_list", router.route("list files").toolCalls.single().toolName)
        val listDocs = router.route("list files in docs")
        assertEquals("file_list", listDocs.toolCalls.single().toolName)
        assertEquals("docs", argsOf(listDocs)["path"]?.jsonPrimitive?.content)

        val mkdir = router.route("create folder notes")
        assertEquals("file_mkdir", mkdir.toolCalls.single().toolName)
        assertEquals("notes", argsOf(mkdir)["path"]?.jsonPrimitive?.content)

        val fSearch = router.route("search files for report")
        assertEquals("file_search", fSearch.toolCalls.single().toolName)
        assertEquals("report", argsOf(fSearch)["query"]?.jsonPrimitive?.content)

        val fRead = router.route("read file welcome.txt")
        assertEquals("file_read", fRead.toolCalls.single().toolName)
        assertEquals("welcome.txt", argsOf(fRead)["path"]?.jsonPrimitive?.content)

        val fDelete = router.route("delete file old.txt")
        assertEquals("file_delete", fDelete.toolCalls.single().toolName)
        assertEquals("old.txt", argsOf(fDelete)["path"]?.jsonPrimitive?.content)

        // Annotation styles
        val accent = router.route("change annotation color to green")
        assertEquals("configure_annotations", accent.toolCalls.single().toolName)
        assertEquals("#10B981", argsOf(accent)["accent_color"]?.jsonPrimitive?.content)

        val bg = router.route("annotation background light")
        assertEquals("configure_annotations", bg.toolCalls.single().toolName)
        assertEquals("#F0F8FAFF", argsOf(bg)["bg_color"]?.jsonPrimitive?.content)

        val txt = router.route("annotation text color white")
        assertEquals("configure_annotations", txt.toolCalls.single().toolName)
        assertEquals("#F8FAFC", argsOf(txt)["text_color"]?.jsonPrimitive?.content)

        // Action speed
        val slow = router.route("slow down")
        assertEquals("set_action_speed", slow.toolCalls.single().toolName)
        assertEquals(0.7f, argsOf(slow)["speed"]?.jsonPrimitive?.content?.toFloat())

        val fast = router.route("speed up")
        assertEquals("set_action_speed", fast.toolCalls.single().toolName)
        assertEquals(1.5f, argsOf(fast)["speed"]?.jsonPrimitive?.content?.toFloat())

        val explicit = router.route("set speed to 1.8")
        assertEquals("set_action_speed", explicit.toolCalls.single().toolName)
        assertEquals(1.8f, argsOf(explicit)["speed"]?.jsonPrimitive?.content?.toFloat())

        // Multi-app workflow chaining
        val ytSearch = router.route("open youtube and search for kotlin")
        assertEquals(listOf("open_app", "click_text", "type_text"), ytSearch.toolCalls.map { it.toolName })
        assertEquals("youtube", argsOf(ytSearch, 0)["app"]?.jsonPrimitive?.content)
        assertEquals("kotlin", argsOf(ytSearch, 2)["text"]?.jsonPrimitive?.content)

        val chromeNav = router.route("open chrome and go to example.com")
        assertEquals(listOf("open_app", "open_url"), chromeNav.toolCalls.map { it.toolName })
        assertEquals("https://example.com", argsOf(chromeNav, 1)["url"]?.jsonPrimitive?.content)

        val browserChain = router.route("open browser and search for compose")
        assertEquals(listOf("browser_search"), browserChain.toolCalls.map { it.toolName })
        assertEquals(MainTab.BROWSER, browserChain.suggestedTab)

        val appScroll = router.route("open reddit and scroll down")
        assertEquals(listOf("open_app", "scroll_screen"), appScroll.toolCalls.map { it.toolName })
        assertEquals("down", argsOf(appScroll, 1)["direction"]?.jsonPrimitive?.content)

        val buildPreview = router.route("build a calculator app and preview it")
        assertEquals(listOf("studio_create_project", "studio_open_preview"), buildPreview.toolCalls.map { it.toolName })
        assertEquals("calculator", argsOf(buildPreview, 0)["template_type"]?.jsonPrimitive?.content)

        // Normalized template aliases
        assertEquals("web_app", argsOf(router.route("create a pomodoro app"))["template_type"]?.jsonPrimitive?.content)
        assertEquals("web_app", argsOf(router.route("create a notes app"))["template_type"]?.jsonPrimitive?.content)
        assertEquals("web_app", argsOf(router.route("create a portfolio website"))["template_type"]?.jsonPrimitive?.content)
    }
}
