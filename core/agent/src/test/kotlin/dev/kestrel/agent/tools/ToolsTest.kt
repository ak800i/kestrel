package dev.kestrel.agent.tools

import dev.kestrel.agent.NetworkAccess
import dev.kestrel.agent.memory.RoutePath
import dev.kestrel.agent.prompt.SystemPrompt
import dev.kestrel.providers.chat.ToolSpec
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Design D10 of sub-project 5: the tools, their order and their schemas, fixed by a golden file (r51). */
class ToolsTest {
    @Test
    fun theToolsAreTheDesignsInTheirOrder() {
        assertEquals(
            listOf(
                "tap", "long_press", "type_text", "scroll", "swipe", "back", "home", "open_app", "open_url", "open_deep_link", "open_settings", "wait",
                "look_closer", "find_contact", "find_media", "share_media", "list_events", "create_event", "set_alarm", "set_timer",
                "list_notifications", "list_sms", "compose_sms", "list_calls", "get_location", "media_control", "navigate", "ask_user", "say",
                "finish", "fail", "memory", "set_slider", "add_contact", "delete_contact", "update_checklist", "search_conversations",
                "skill",
                "list_alarms",
                "repeat",
                "wait_for_time", "wait_for_notification", "wait_for_screen",
                "web_search", "web_fetch",
                "list_files", "read_file", "open_file", "move_file", "delete_file", "install_apk",
            ),
            Tools.ALL.map { it.name },
        )
        assertEquals("set_timer", Tools.spec(Tools.SET_TIMER)!!.name)
        assertNull(Tools.spec("make_routine"))
    }

    @Test
    fun onlyTheToolsThatActOnAnElementDeclareACategoryAndEveryScreenToolAReason() {
        val screenTools = Tools.ALL.map { it.name }.takeWhile { it != Tools.FIND_CONTACT }
        for (tool in Tools.ALL) {
            val properties = tool.parameters["properties"] as JsonObject
            val required = (tool.parameters["required"] as? JsonArray).orEmpty().map { (it as JsonPrimitive).content }
            assertEquals(tool.name, tool.name in Tools.WITH_CATEGORY, "category" in properties)
            assertEquals(tool.name, tool.name in Tools.WITH_CATEGORY, "category" in required)
            // set_slider acts on an element but comes last, because a new tool goes at the end of the list (spec 11.4).
            assertEquals(tool.name, tool.name in screenTools || tool.name in setOf(Tools.FAIL, Tools.SET_SLIDER, Tools.REPEAT), "reason" in required)
        }
    }

    @Test
    fun theFinishNotesShowARouteNoteThatKestrelKeepsAndThePromptGivesTheSame() {
        val properties = Tools.spec(Tools.FINISH)!!.parameters["properties"] as JsonObject
        val notes = ((properties["notes"] as JsonObject)["description"] as JsonPrimitive).content
        val example = notes.substringAfter("such as: ").substringBefore(". ")

        assertNotNull(example, RoutePath.parse(example))
        assertTrue(SystemPrompt.of(Capabilities.ALL, marked = false).contains(example))
    }

    private fun json(tools: List<ToolSpec>): String = tools.joinToString("\n") { tool ->
        buildJsonObject {
            put("name", tool.name)
            put("description", tool.description)
            put("parameters", tool.parameters)
        }.toString()
    }

    private fun golden(file: String): String = javaClass.getResourceAsStream("/golden/$file")!!.bufferedReader().use { it.readText() }.trimEnd('\n')

    @Test
    fun theToolsJsonMatchesItsGoldenFile() {
        assertEquals(golden("tools.jsonl"), json(Tools.offered(Capabilities(dataTools = true))))
    }

    // D55: web access adds its tools at the end of the list and changes no other tool; web_search needs a search service too.
    @Test
    fun webAccessAddsItsToolsAtTheEndOfTheListAndASearchOnlyWithAService() {
        val restricted = Tools.offered(Capabilities.of(dataTools = true, NetworkAccess.RESTRICTED, webSearch = true))
        val full = Tools.offered(Capabilities.of(dataTools = true, NetworkAccess.FULL))
        val searching = Tools.offered(Capabilities.of(dataTools = true, NetworkAccess.FULL, webSearch = true))

        assertTrue(restricted.none { it.name in Tools.WEB })
        assertEquals(restricted, full.dropLast(1))
        assertEquals("web_fetch", full.last().name)
        assertEquals(restricted, searching.dropLast(2))
        assertEquals(listOf("web_search", "web_fetch"), searching.takeLast(2).map { it.name })
        assertEquals(golden("tools-web.jsonl"), json(full))
        assertEquals(golden("tools-web-search.jsonl"), json(searching))
    }

    // D56: All-files access adds the six file tools at the end of the list, whatever the web access, and changes no other tool.
    @Test
    fun allFilesAccessAddsItsSixToolsAtTheEndOfTheList() {
        for (search in listOf(false, true)) {
            for (network in NetworkAccess.entries) {
                val without = Tools.offered(Capabilities.of(dataTools = true, network, search))
                val with = Tools.offered(Capabilities.of(dataTools = true, network, search, allFiles = true))

                assertTrue(without.none { it.name in Tools.FILES })
                assertEquals(without, with.dropLast(6))
                assertEquals(golden("tools-files.jsonl"), json(with.takeLast(6)))
            }
        }
    }

    @Test
    fun fullNetworkAndAllFilesAccessWithoutDataToolsOfferNoneOfTheirTools() {
        val capabilities = Capabilities.of(dataTools = false, NetworkAccess.FULL, webSearch = true, allFiles = true)

        assertEquals(Capabilities(dataTools = false), capabilities)
        assertTrue(Tools.offered(capabilities).none { it.name in Tools.WEB + Tools.FILES })
    }

    // Plan 9B, decision 20 and R2-7: with "Use data tools" off the round offers every other tool in its order, described
    // without a data tool, as its golden file fixes them; with it on, the tools are as today.
    @Test
    fun theScreenOnlyToolsLeaveOutTheDataAndIntentToolsAndMatchTheirGoldenFile() {
        val screenOnly = Tools.offered(Capabilities(dataTools = false))
        val json = json(screenOnly)

        assertEquals(Tools.ALL.map { it.name }.filter { it !in Tools.DATA_AND_INTENT + Tools.WEB + Tools.FILES }, screenOnly.map { it.name })
        // Plan 9A's list_alarms reads the clock's alarms as data, as list_events reads the calendar's (plan 9B, Task 9M).
        assertFalse(Tools.LIST_ALARMS in screenOnly.map { it.name })
        assertFalse(json.contains("data tool"))
        // No description names a tool that the round does not offer, such as list_events in the placeholders' rule (Task 9M).
        for (tool in Tools.DATA_AND_INTENT) assertFalse(tool, Regex("\\b$tool\\b").containsMatchIn(json))
        assertTrue(Tools.OPEN_APP in screenOnly.map { it.name })
        assertEquals(Tools.ALL, Tools.offered(Capabilities.ALL))
        assertEquals(golden("tools-screen-only.jsonl"), json)
    }

    // Spec 22.5.5 and 11.4: memory takes remember's place, forget's goes, and every later tool keeps its order.
    @Test
    fun memoryTakesRemembersPlaceAndForgetIsGone() {
        val names = Tools.ALL.map { it.name }

        assertEquals(names.indexOf("fail") + 1, names.indexOf("memory"))
        assertEquals(names.indexOf("memory") + 1, names.indexOf("set_slider"))
        assertFalse("remember" in names || "forget" in names)
    }

    // Spec 22.5.5: memory's arguments, each action by its fixed word.
    @Test
    fun memorysArgumentsAndActions() {
        assertEquals(setOf("action", "query", "entry", "replacement", "file"), Tools.argumentNames("memory"))
        assertEquals(listOf("recall", "add", "change", "remove"), MemoryAction.entries.map { it.wire })
    }
}
