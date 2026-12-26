package dev.kestrel.app.conversation

import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.kestrel.agent.guidance.GuidanceText
import dev.kestrel.agent.testing.ScriptedModel
import dev.kestrel.agent.testing.ScriptedModel.Companion.call
import dev.kestrel.app.agent.AgentTests
import dev.kestrel.app.customization.RoundOverrides
import dev.kestrel.app.debug.ConversationHooks
import dev.kestrel.app.debug.CustomizationHooks
import dev.kestrel.app.debug.EvaluationSessions
import dev.kestrel.app.screen.ScreenServiceRule
import dev.kestrel.app.screen.ScreenServiceRule.Companion.FIXTURES
import dev.kestrel.app.voice.VoiceTests
import dev.kestrel.customization.store.ChangeResult
import dev.kestrel.customization.store.OwnEdit
import dev.kestrel.providers.chat.ChatMessage
import dev.kestrel.providers.chat.ChatRequest
import dev.kestrel.providers.chat.Part
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/**
 * A skill that the owner starts with its `/` (main spec 22.6.3; plan 8F, Task 4) on kestrel-api37: each command is typed as
 * the conversation screen reads it, through the debug hook conversation-type, in an evaluation session whose store holds the
 * test's skill, with plan 5A's scripted model, so that no test calls a provider or touches the owner's store; his data is
 * as it was afterwards, by the hook's hashes. Each test closes its session and deletes its conversations.
 */
@RunWith(AndroidJUnit4::class)
class SkillStartDeviceTest {
    @get:Rule
    val screen = ScreenServiceRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val graph get() = TypedTests.graph
    private val sessions get() = EvaluationSessions.of(graph)
    private var session: String? = null

    private val fail = call("fail", null, null, null, "reason" to "I stop here.")
    private val loadNotes = call("skill", null, null, null, "name" to NAME, "file" to "notes.md")

    @After
    fun cleanUp() {
        try {
            TypedTests.finish()
        } finally {
            try {
                session?.let { runBlocking { sessions.close(it) } }
            } finally {
                screen.shell("am force-stop $FIXTURES")
            }
        }
    }

    private fun ownerCheck(): String = runBlocking {
        CustomizationHooks(graph, context).run("CUSTOMIZATION_EVAL", Bundle().apply { putString("do", "owner-check") })
    }

    // A new session whose store holds [files], each the owner's own edit there, approved.
    private fun sessionWith(vararg files: Pair<String, String>): String = runBlocking {
        val id = sessions.create(RoundOverrides.NONE).also { session = it }
        val store = requireNotNull(sessions.open(id)).store
        for ((path, text) in files) assertTrue(path, store.save(OwnEdit(null, path, text, null)) is ChangeResult.Done)
        id
    }

    // Session [id]'s space, whose rounds take the test's scripted model.
    private fun space(id: String) = requireNotNull(runBlocking { sessions.open(id) })

    // Types [words] with the run's marker in [session]'s context, as the conversation screen reads typed words, and returns
    // the number of the command that they started.
    private fun type(words: String, session: String): Int {
        val conversations = graph.conversations
        val before = conversations.view.value.command
        val extras = Bundle().apply {
            putString("text", TypedTests.marked(words))
            putString("tag", "8f4-" + UUID.randomUUID().toString().take(8))
            putString("session", session)
        }
        runBlocking { ConversationHooks(graph, context).run("CONVERSATION_TYPE", extras) }
        check(VoiceTests.waitUntil(5_000) { conversations.view.value.command > before }) { "The typed words started no command" }
        conversations.view.value.id?.let(TypedTests::own)
        return conversations.view.value.command
    }

    // The texts of [request]: its context and its messages' texts.
    private fun textOf(request: ChatRequest): String = (
        listOfNotNull(request.context) + request.messages.mapNotNull { message ->
            when (message) {
                is ChatMessage.User -> message.parts.filterIsInstance<Part.Text>().joinToString("\n") { it.text }
                is ChatMessage.ToolResult -> message.text
                is ChatMessage.Assistant -> null
            }
        }
        ).joinToString("\n")

    private fun lastResult(request: ChatRequest): String = request.messages.filterIsInstance<ChatMessage.ToolResult>().last().text

    // Spec 22.6.3: a typed `/name task` starts a goal whose first request holds the skill's SKILL.md under its header, as if
    // the model had loaded it.
    @Test
    fun aTypedSlashStartSendsAFirstRequestThatHoldsTheSkillsFileUnderItsHeader() {
        val before = ownerCheck()
        val id = sessionWith(SKILL_PATH to skill(""))
        screen.open("ViewsActivity", "Views fixture")
        val model = ScriptedModel(listOf(fail))
        TypedTests.prepare(model, space(id))

        AgentTests.ended(type("/$NAME Look at the fixture", id))

        val first = textOf(model.requests.first())
        assertTrue(first.contains(GuidanceText.skillHeader(NAME, null, SKILL_PATH)))
        assertTrue(first.contains(BODY))
        assertEquals(NAME, graph.conversations.view.value.records.last().skill)
        assertEquals(before, ownerCheck())
    }

    // Spec 22.6.3: a skill with disable-model-invocation loads its linked file in the command that its `/` started, and the
    // skill tool refuses it in another command of the same session.
    @Test
    fun aSkillThatOnlyTheOwnerStartsLoadsInItsSlashCommandAndIsRefusedInAnother() {
        val before = ownerCheck()
        val id = sessionWith(SKILL_PATH to skill("disable-model-invocation: true\n"), "skills/$NAME/notes.md" to NOTES)
        screen.open("ViewsActivity", "Views fixture")
        val model = ScriptedModel(listOf(loadNotes, fail, loadNotes, fail))
        TypedTests.prepare(model, space(id))

        AgentTests.ended(type("/$NAME Look at the fixture", id))
        AgentTests.ended(type("Look at the fixture again", id))

        val (started, other) = model.requests[1] to model.requests[3]
        assertTrue(lastResult(started).contains("loaded the file \"notes.md\" of the owner's skill \"$NAME\"."))
        assertTrue(lastResult(started).contains(NOTES.trim()))
        assertTrue(lastResult(other).contains("The owner starts this skill himself."))
        assertFalse(lastResult(other).contains(NOTES.trim()))
        assertEquals(before, ownerCheck())
    }

    private companion object {
        const val NAME = "kestrel-start-test"
        const val SKILL_PATH = "skills/$NAME/SKILL.md"
        const val BODY = "Look at the fixture's screen first; read the notes when they help."
        const val NOTES = "The fixture's notes: its Views screen has one button.\n"

        fun skill(fields: String) = "---\nname: $NAME\ndescription: Looks at the fixture.\n$fields---\n$BODY Read [the notes](notes.md).\n"
    }
}
