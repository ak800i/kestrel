package dev.kestrel.app.debug

import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.agent.guidance.RouteDraft
import dev.kestrel.agent.memory.MemoryDraft
import dev.kestrel.agent.memory.Recording
import dev.kestrel.agent.memory.Routine
import dev.kestrel.agent.memory.RoutineMaker
import dev.kestrel.agent.memory.RoutineStep
import dev.kestrel.agent.memory.SkillDraft
import dev.kestrel.agent.memory.SkillDrafts
import dev.kestrel.agent.observe.Quoting
import dev.kestrel.agent.port.ModelPort
import dev.kestrel.agent.testing.FakeLog
import dev.kestrel.agent.testing.ScriptedModel
import dev.kestrel.agent.tools.Tools
import dev.kestrel.app.debug.TestHooks.HookError
import dev.kestrel.customization.format.Layout
import dev.kestrel.customization.format.RoutineFormat
import dev.kestrel.customization.learning.SuggestionDesk
import dev.kestrel.customization.store.ChangeResult
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.EntryUsage
import dev.kestrel.customization.store.ItemLines
import dev.kestrel.customization.store.ItemUsage
import dev.kestrel.customization.store.OwnEdit
import dev.kestrel.customization.store.Provenance
import dev.kestrel.customization.store.Replays
import dev.kestrel.customization.store.RoutineOff
import dev.kestrel.customization.store.UseRows
import dev.kestrel.customization.testing.MemoryRows
import dev.kestrel.customization.testing.testStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The learning loop's hooks of an evaluation session (spec 22.8 and 22.9.1; plan 8H, Task 11): learning-state,
 * suggestion-accept, skill-draft and draft-approve, on a session's store in memory, with the scripted model of a dry script.
 */
class LearningHooksTest {
    private val rows = MemoryRows()
    private var now = 1_000L
    private var ids = 0
    private val store = testStore(CustomizationContext.Evaluation(SESSION), rows, { now }, { "id${++ids}" })
    private val desk = SuggestionDesk(store)
    private val recording = Recording("open the fixture chat", listOf(RoutineStep(Tools.TAP, key = "chat", label = "\"Saved Messages\"")), SIGNATURE)

    // The hooks of this test's one open session, whose dry scripts are [scripts] by their names.
    private fun hooks(scope: CoroutineScope, scripts: Map<String, String> = emptyMap(), live: ModelPort? = null) = LearningHooks(
        storage = { session -> SessionStorage(store, rows).takeIf { session == SESSION } },
        drafts = SkillDrafts(scope, { FakeLog() }, {}) { _, error -> throw error },
        scripts = { name -> scripts[name] },
        live = { live },
        quoting = { Quoting.OFF },
        nowMillis = { now },
        io = Dispatchers.Unconfined,
    )

    private suspend fun save(path: String, text: String): String =
        (store.save(OwnEdit(null, path, text, null)) as ChangeResult.Done).item

    // The hook's refusal of [call], which must refuse before it reads or changes anything.
    private suspend fun refused(call: suspend () -> Unit): HookError {
        try {
            call()
        } catch (e: HookError) {
            return e
        }
        throw AssertionError("The hook did not refuse the call")
    }

    // Behaviour 7: learning-state counts the session's units (route lines, memory entries, instructions files with text of
    // their own, skills) whether or not they have rows, and those whose rows have uses or failed runs; a row whose line no
    // approved revision holds counts nothing. It is refused without a session, and for one that is not open.
    @Test
    fun learningStateCountsTheSessionsUnitsAndTheirRowsAndIsRefusedWithoutASession() = runTest {
        val app = "instructions/apps/dev.kestrel.testapp.instructions.md"
        val appText = "---\napplyTo: 'app:dev.kestrel.testapp'\n---\n## Routes\n- tap \"Chats\"\n- open \"Chats\" → tap \"Bank\"\n"
        val chats = save(app, appText)
        val settings = save("instructions/apps/com.android.settings.instructions.md", "Prefer the search field.\n\n## Routes\n- open \"Display\" → tap \"Dark theme\"\n")
        val memoryText = "- gate code = blue\n- I prefer short answers.\n"
        val memory = save(Layout.OWNER_MEMORY, memoryText)
        val skill = save("skills/fixture-chats/SKILL.md", "---\nname: fixture-chats\ndescription: Opens a chat.\n---\nOpen the chat.\n")
        val routine = save("skills/stale-chats/routine.json", RoutineFormat.write(Routine("stale chats", listOf("open the stale chats"), emptyList(), listOf(RoutineStep(Tools.TAP, key = "stale")))).decodeToString())
        val routes = ItemLines.of(app, appText.encodeToByteArray()).routes
        val entries = ItemLines.of(Layout.OWNER_MEMORY, memoryText.encodeToByteArray()).entries
        rows.write { tables ->
            fun line(item: String, line: String, uses: Int, failed: Int) =
                UseRows.putEntry(tables, "row${++ids}", EntryUsage(item, UseRows.lineFingerprint(line), Provenance.LEARNED, 1, failed, uses = uses))
            line(chats, routes[0], uses = 2, failed = 0)
            line(chats, routes[1], uses = 0, failed = 3)
            line(chats, "- tap \"Gone\"", uses = 4, failed = 4)
            line(memory, entries[0], uses = 1, failed = 1)
            UseRows.putItem(tables, "row${++ids}", ItemUsage(settings, Provenance.OWNER, failedRuns = 1))
            UseRows.putItem(tables, "row${++ids}", ItemUsage(skill, Provenance.LEARNED, uses = 1))
            UseRows.putItem(tables, "row${++ids}", ItemUsage(routine, Provenance.OWNER, replays = Replays(2, RoutineOff(step = 1, at = 5))))
            repeat(2) { UseRows.countVerified(tables) }
        }
        val drafted = desk.offerSkill(SIGNATURE, recording, null)!!
        desk.stageDraft(drafted.id, SkillDraft("Fixture chat", "Opens it.", "Tap it.", Routine("fixture chat", listOf("open my saved messages"), emptyList(), recording.steps), SIGNATURE))
        desk.offerSkill("$SIGNATURE.again", recording.copy(signature = "$SIGNATURE.again"), null)!!
        val hooks = hooks(backgroundScope)

        assertEquals(
            "verified=2 lines=3 linesUsed=1 linesFailed=1 entries=2 entriesUsed=1 entriesFailed=1 files=1 filesFailed=1 skills=1 skillsUsed=1 " +
                "skillsFailed=0 outOfDate=1 routinesOff=1 offStep=1 suggestions=0,0,1 drafts=1 removals=0",
            hooks.state(SESSION),
        )
        assertTrue(refused { hooks.state(null) }.message.contains("--es session"))
        assertTrue(refused { hooks.state(OTHER) }.message.contains("not open"))
    }

    // Behaviour 8: suggestion-accept accepts the oldest waiting suggestion by its kind and answers the learned lines that
    // its Accept added and the items that it made or changed: a route's new private file, a memory entry added to the
    // owner's existing file, which keeps its privacy; a skill offer is answered by skill-draft, so it stays as it was.
    @Test
    fun suggestionAcceptAnswersByKindAndLeavesASkillOfferAsItWas() = runTest {
        save(Layout.OWNER_MEMORY, "- I prefer short answers.\n")
        val route = RouteDraft("dev.kestrel.testapp", "Kestrel fixtures", "tap \"Chats\"", null, null)
        desk.proposeRoutes(listOf(route))
        desk.proposeRoutes(listOf(route)).single()
        now += 1
        desk.proposeMemory(listOf(MemoryDraft("gate colour = blue"))).single()
        now += 1
        val offer = desk.offerSkill(SIGNATURE, recording, null)!!
        val hooks = hooks(backgroundScope)

        assertEquals("kind=route pending=3 accepted=yes lines=1 files=1 private=yes", hooks.accept(SESSION))
        assertEquals("kind=memory pending=2 accepted=yes lines=1 files=1 private=no", hooks.accept(SESSION))
        assertEquals("kind=skill-offer pending=1 accepted=no lines=0 files=0 private=no", hooks.accept(SESSION))
        assertEquals(listOf(offer.id), desk.pending().map { it.id })
        assertTrue(refused { hooks.accept(null) }.message.contains("--es session"))
    }

    // Behaviour 9: skill-draft answers the session's oldest skill offer yes and drafts it with the scripted model of a dry
    // script; draft-approve approves the draft's group as private files, whose routine then matches. Both are refused without
    // a session, and skill-draft with a script that is no dry script's, which changes nothing.
    @Test
    fun skillDraftAndDraftApproveAnswerAndAreRefusedWithoutASessionOrADryScript() = runTest {
        val offer = desk.offerSkill(SIGNATURE, recording, null)!!
        val hooks = hooks(backgroundScope, mapOf(DRAFT to DRAFT_SCRIPT, "broken.json" to "{\"tool\": \"finish\"}"))

        for (script in listOf("../$DRAFT", "missing.json", "broken.json", null)) {
            refused { hooks.draft(SESSION, script) }
        }
        refused { hooks.draft(null, DRAFT) }
        assertEquals(listOf(offer.id), desk.pending().map { it.id })

        assertEquals("drafted=yes staged=2", hooks.draft(SESSION, DRAFT))
        assertEquals("drafted=no staged=0", hooks.draft(SESSION, DRAFT))
        refused { hooks.approve(null) }
        assertEquals("approved=2 private=yes", hooks.approve(SESSION))
        assertEquals("approved=0 private=no", hooks.approve(SESSION))
        assertEquals("match=yes", CustomizationHookAnswers.routineMatch("open my saved messages", store))
    }

    // 1.4.1: whether the profile's own model drafts phrasings that a routine carries out word for word, only in a live session.
    @Test
    fun withoutAScriptTheLiveSessionsModelDraftsTheSkill() = runTest {
        desk.offerSkill(SIGNATURE, recording, null)!!

        assertTrue(refused { hooks(backgroundScope).draft(SESSION, null) }.message.contains("live session"))
        assertEquals("drafted=yes staged=2", hooks(backgroundScope, live = AgentScripts.model(DRAFT_SCRIPT)).draft(SESSION, null))
    }

    private companion object {
        const val SESSION = "0123456789abcdef"
        const val OTHER = "fedcba9876543210"
        const val SIGNATURE = "messaging.open_chat.fixtures"
        const val DRAFT = "skill-draft.json"
        val DRAFT_SCRIPT = "[" + ScriptedModel.json(
            mapOf(
                "tool" to RoutineMaker.DRAFT_TOOL_NAME,
                "arguments" to mapOf(
                    "name" to "Fixture chat",
                    "description" to "Opens Saved Messages in the fixture app.",
                    "instructions" to "Tap Saved Messages.",
                    "slots" to emptyList<Any>(),
                    "uses" to emptyList<Any>(),
                    "phrasings" to listOf("open my saved messages", "show my saved messages", "go to my saved messages"),
                ),
            ),
        ) + "]"
    }
}
