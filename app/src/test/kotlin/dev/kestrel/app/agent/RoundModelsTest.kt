package dev.kestrel.app.agent

import dev.kestrel.agent.EndReason
import dev.kestrel.agent.port.ModelChoice
import dev.kestrel.agent.port.ModelPort
import dev.kestrel.agent.testing.ScriptedModel
import dev.kestrel.agent.transcript.RunChoice
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/** How a round's model is chosen (design D28 of sub-project 5; plans 7D and 8B). */
class RoundModelsTest {
    private val profileModel = ScriptedModel(emptyList())
    private val asked = mutableListOf<String?>()
    private val choices = mutableListOf<ModelChoice>()
    private var live = false
    private var profile: ModelPort? = profileModel
    private var resolved = RunChoice.AUTO

    private fun models(debuggable: Boolean) = RoundModels(debuggable, { live }, { lightweight, choice ->
        asked += lightweight
        choices += choice
        profile
    }) { resolved }

    @Test
    fun aReleaseBuildUsesTheDefaultProfileOrSaysThatNoneIsSetUp() = runTest {
        val release = models(debuggable = false)

        assertSame(profileModel, (release.choose(mapOf(RoundModels.MODEL to "gpt-5-mini"), ModelChoice.Auto) as RoundModels.Choice.Model).port)
        assertEquals(listOf<String?>(null), asked)

        profile = null
        assertEquals(RoundModels.Choice.Refused(AgentTexts.NO_PROFILE, EndReason.NO_PROFILE), release.choose(emptyMap(), ModelChoice.Auto))
    }

    @Test
    fun aDebugBuildRunsOnlyWithAScriptOrInALiveSitting() = runTest {
        val debug = models(debuggable = true)
        val refused = RoundModels.Choice.Refused(AgentTexts.couldNotStart(AgentTexts.TEST_BUILD), EndReason.NO_PROFILE)

        assertEquals(refused, debug.choose(emptyMap(), ModelChoice.Auto))
        // The hook's extra live counts only while a live sitting is open.
        assertEquals(refused, debug.choose(mapOf(RoundModels.LIVE to "true"), ModelChoice.Auto))

        live = true
        val chosen = debug.choose(mapOf(RoundModels.LIVE to "true", RoundModels.MODEL to "gpt-5-mini"), ModelChoice.Auto) as RoundModels.Choice.Model
        assertSame(profileModel, chosen.port)
        assertEquals(listOf<String?>("gpt-5-mini"), asked)

        live = false
        val script = ScriptedModel(emptyList())
        debug.modelOverride = script
        assertEquals(script.model, (debug.choose(emptyMap(), ModelChoice.Auto) as RoundModels.Choice.Model).port.model)
    }

    // Plan 8B: the conversation's choice reaches the profile's model; the debug build's scripted model keeps its transport
    // and takes the choice as it resolved, whose rules its run keeps.
    @Test
    fun theConversationsChoiceReachesTheProfileAndTheScriptedModelTakesItsResolvedChoice() = runTest {
        val pin = ModelChoice.Pinned("profile-1", "gpt-6-luna")
        models(debuggable = false).choose(emptyMap(), pin)
        assertEquals(listOf<ModelChoice>(pin), choices)

        val debug = models(debuggable = true)
        debug.modelOverride = ScriptedModel(emptyList())
        resolved = RunChoice.FELL_BACK

        assertEquals(RunChoice.FELL_BACK, (debug.choose(emptyMap(), pin) as RoundModels.Choice.Model).port.model.choice)
    }

    // Review M4 of plan 8C's Task 12: every model that a round gets, a goal's or "save that as"'s, scripted or live, goes
    // past the request watch that a debug build installs; without one it is the model itself.
    @Test
    fun everyChosenModelGoesPastTheRequestWatch() = runTest {
        val debug = models(debuggable = true)
        val script = ScriptedModel(emptyList())
        debug.modelOverride = script
        val watched = mutableListOf<ModelPort>()
        debug.requestWatch = { port -> port.also { watched += it } }

        val scripted = (debug.choose(emptyMap(), ModelChoice.Auto) as RoundModels.Choice.Model).port
        live = true
        val profiled = (debug.choose(mapOf(RoundModels.LIVE to "true"), ModelChoice.Auto) as RoundModels.Choice.Model).port

        assertEquals(listOf(scripted, profiled), watched)
        assertSame(profileModel, profiled)
        debug.requestWatch = null
        assertSame(profileModel, (debug.choose(mapOf(RoundModels.LIVE to "true"), ModelChoice.Auto) as RoundModels.Choice.Model).port)
    }
}
