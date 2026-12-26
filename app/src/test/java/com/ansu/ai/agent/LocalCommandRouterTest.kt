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

        // Multi-app workflow chaining: YouTube uses direct search deep link; generic apps use open_app -> click_text -> type_text
        val ytSearch = router.route("open youtube and search for kotlin")
        assertEquals(listOf("open_url"), ytSearch.toolCalls.map { it.toolName })
        assertEquals("https://www.youtube.com/results?search_query=kotlin", argsOf(ytSearch, 0)["url"]?.jsonPrimitive?.content)

        val igSearch = router.route("open instagram and search for kotlin")
        assertEquals(listOf("open_app", "click_text", "type_text"), igSearch.toolCalls.map { it.toolName })
        assertEquals("instagram", argsOf(igSearch, 0)["app"]?.jsonPrimitive?.content)
        assertEquals("kotlin", argsOf(igSearch, 2)["text"]?.jsonPrimitive?.content)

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

    @Test
    fun routesHindiHinglishDocsResearchAndMinimize() {
        // Apps (Hinglish & Devanagari)
        assertEquals("open_app", router.route("youtube kholo").toolCalls.single().toolName)
        assertEquals("open_app", router.route("whatsapp chalu karo").toolCalls.single().toolName)
        assertEquals("यूट्यूब", argsOf(router.route("यूट्यूब खोलो"))["app"]?.jsonPrimitive?.content)
        assertEquals("सेटिंग्स", argsOf(router.route("सेटिंग्स खोलो"))["app"]?.jsonPrimitive?.content)

        // Screen (Hinglish & Devanagari)
        assertEquals("read_screen", router.route("screen pe kya hai").toolCalls.single().toolName)
        assertEquals("read_screen", router.route("स्क्रीन पढ़ो").toolCalls.single().toolName)
        assertEquals("down", argsOf(router.route("niche scroll karo"))["direction"]?.jsonPrimitive?.content)
        assertEquals("up", argsOf(router.route("ऊपर जाओ"))["direction"]?.jsonPrimitive?.content)
        assertEquals("press_back", router.route("wapas jao").toolCalls.single().toolName)
        assertEquals("press_back", router.route("वापस जाओ").toolCalls.single().toolName)
        assertEquals("press_home", router.route("होम जाओ").toolCalls.single().toolName)
        assertEquals("open_recents", router.route("recents dikhao").toolCalls.single().toolName)

        // Phone (Hinglish & Devanagari)
        assertTrue(argsOf(router.route("torch jalao"))["enabled"]?.jsonPrimitive?.boolean == true)
        assertFalse(argsOf(router.route("torch band karo"))["enabled"]?.jsonPrimitive?.boolean == true)
        assertTrue(argsOf(router.route("टॉर्च जलाओ"))["enabled"]?.jsonPrimitive?.boolean == true)
        assertEquals("get_battery", router.route("battery kitni hai").toolCalls.single().toolName)
        assertEquals("get_battery", router.route("बैटरी कितनी है").toolCalls.single().toolName)
        assertEquals(7, argsOf(router.route("alarm lagao 7 baje"))["hour"]?.jsonPrimitive?.int)
        assertEquals(300, argsOf(router.route("timer lagao 5 minute"))["duration_seconds"]?.jsonPrimitive?.int)
        assertEquals("up", argsOf(router.route("awaaz badhao"))["direction"]?.jsonPrimitive?.content)
        assertEquals("down", argsOf(router.route("awaaz kam karo"))["direction"]?.jsonPrimitive?.content)

        // Research
        assertEquals("web_research", router.route("research Kotlin coroutines").toolCalls.single().toolName)
        assertEquals("AI", argsOf(router.route("research karo AI"))["query"]?.jsonPrimitive?.content)
        assertEquals("weather", argsOf(router.route("google pe dhundho weather"))["query"]?.jsonPrimitive?.content)
        assertEquals("news", argsOf(router.route("खोजो news"))["query"]?.jsonPrimitive?.content)

        // Docs / Office
        val docx = router.route("document banao Project Report")
        assertEquals("doc_create_document", docx.toolCalls.single().toolName)
        assertEquals("docx", argsOf(docx)["format"]?.jsonPrimitive?.content)
        val pdf = router.route("pdf banao Invoice")
        assertEquals("pdf", argsOf(pdf)["format"]?.jsonPrimitive?.content)
        assertEquals("doc_create_spreadsheet", router.route("excel banao Budget").toolCalls.single().toolName)
        assertEquals("doc_create_presentation", router.route("ppt banao Pitch").toolCalls.single().toolName)
        assertEquals("doc_list", router.route("documents dikhao").toolCalls.single().toolName)

        // Coding, memory, minimize/expand, speed
        assertEquals("calculator", argsOf(router.route("calculator app banao"))["template_type"]?.jsonPrimitive?.content)
        assertEquals("memory_save", router.route("yaad rakho dark mode").toolCalls.single().toolName)
        assertEquals("memory_save", router.route("याद रखो मेरी मीटिंग 5 बजे है").toolCalls.single().toolName)
        assertEquals("memory_list", router.route("meri memory dikhao").toolCalls.single().toolName)
        assertTrue(argsOf(router.route("minimize karo"))["minimized"]?.jsonPrimitive?.boolean == true)
        assertFalse(argsOf(router.route("bada karo"))["minimized"]?.jsonPrimitive?.boolean == true)
        assertEquals(0.7f, argsOf(router.route("speed dheemi karo"))["speed"]?.jsonPrimitive?.content?.toFloat())
        assertEquals(1.5f, argsOf(router.route("speed tez karo"))["speed"]?.jsonPrimitive?.content?.toFloat())
    }

    @Test
    fun routesMultiStepYouTubePlayAndGenericChains() {
        // Exact user phrasing: "open youtube and on any songs"
        val anySong = router.route("open youtube and on any songs")
        assertTrue(anySong.matched)
        assertEquals(listOf("open_url", "click_first_video"), anySong.toolCalls.map { it.toolName })
        assertEquals(
            "https://www.youtube.com/results?search_query=trending+songs",
            argsOf(anySong, 0)["url"]?.jsonPrimitive?.content
        )
        assertEquals("trending songs", argsOf(anySong, 1)["query"]?.jsonPrimitive?.content)

        // Specific song
        val specific = router.route("open youtube and play arijit singh kesariya")
        assertEquals(listOf("open_url", "click_first_video"), specific.toolCalls.map { it.toolName })
        assertTrue(argsOf(specific, 0)["url"]?.jsonPrimitive?.content.orEmpty().contains("arijit+singh+kesariya"))

        // Reverse phrasing
        val playOnYt = router.route("play shape of you on youtube")
        assertEquals(listOf("open_url", "click_first_video"), playOnYt.toolCalls.map { it.toolName })
        assertTrue(argsOf(playOnYt, 0)["url"]?.jsonPrimitive?.content.orEmpty().contains("shape+of+you"))

        // Hinglish & Hindi
        val hiChain = router.route("youtube kholo aur koi bhi song bajao")
        assertEquals(listOf("open_url", "click_first_video"), hiChain.toolCalls.map { it.toolName })
        assertTrue(argsOf(hiChain, 0)["url"]?.jsonPrimitive?.content.orEmpty().contains("hindi+trending+songs"))

        // Chrome direct search
        val chromeSearch = router.route("open chrome and search for cricket news")
        assertEquals(listOf("open_url"), chromeSearch.toolCalls.map { it.toolName })
        assertEquals("https://www.google.com/search?q=cricket+news", argsOf(chromeSearch, 0)["url"]?.jsonPrimitive?.content)

        // Generic recursive split when BOTH steps match locally
        val multi = router.route("open settings and turn on flashlight")
        assertTrue(multi.matched)
        assertEquals(listOf("open_app", "set_flashlight"), multi.toolCalls.map { it.toolName })

        // Critical regression: when step 2 is NOT matched locally, tryOpenApp MUST NOT swallow step 1!
        val complex = router.route("open whatsapp and tell mom I will reach late")
        assertFalse("Complex 2-step command must not be swallowed as open_app", complex.matched)
        assertTrue("Expected empty toolCalls so LLM handles full task", complex.toolCalls.isEmpty())
    }
}
