package dev.kestrel.app.settings

import dev.kestrel.voice.VoiceChoice
import dev.kestrel.voice.models.Engine
import dev.kestrel.voice.models.Model
import dev.kestrel.voice.models.ModelFile
import dev.kestrel.voice.models.ModelStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupChecklistTest {
    private val nothingSetUp = SetupStatus(
        serviceOn = false,
        microphoneAllowed = false,
        notificationsAllowed = false,
        batteryUnrestricted = false,
        voiceAccessOn = false,
    )

    @Test
    fun aNewInstallStillHasTheAndroidStepsToDo() {
        assertEquals(
            mapOf(
                SetupStep.COPY_MODELS to StepState.TO_DO,
                SetupStep.ACCESSIBILITY_SERVICE to StepState.TO_DO,
                SetupStep.MICROPHONE_AND_NOTIFICATIONS to StepState.TO_DO,
                SetupStep.BATTERY to StepState.TO_DO,
                SetupStep.DEFAULT_ASSISTANT to StepState.OPTIONAL,
                SetupStep.CALLS to StepState.OPTIONAL,
                SetupStep.PROVIDER to StepState.TO_DO,
                SetupStep.NOTIFICATION_ACCESS to StepState.OPTIONAL,
                SetupStep.AGENT_FREE_APPS to StepState.OPTIONAL,
                SetupStep.VOICE_ACCESS to StepState.DONE,
                SetupStep.FOLDER to StepState.OPTIONAL,
                SetupStep.TEACH_NAME to StepState.OPTIONAL,
            ),
            SetupChecklist.states(nothingSetUp),
        )
    }

    // Section 15, step 12 (spec 22.4.1): choosing Kestrel's folder is optional.
    // D56: Kestrel never asks for All-files access, so no step stands for it.
    @Test
    fun theFileToolsAccessesChangeNoStep() {
        assertEquals(SetupChecklist.states(nothingSetUp), SetupChecklist.states(nothingSetUp.copy(allFiles = true, installerAllowed = true)))
    }

    @Test
    fun choosingKestrelsFolderIsOptional() {
        assertEquals(StepState.OPTIONAL, SetupChecklist.states(nothingSetUp).getValue(SetupStep.FOLDER))
        assertEquals(StepState.DONE, SetupChecklist.states(nothingSetUp.copy(folderChosen = true)).getValue(SetupStep.FOLDER))
    }

    @Test
    fun teachingKestrelTheOwnersVoiceIsOptional() {
        assertEquals(StepState.DONE, SetupChecklist.states(nothingSetUp.copy(nameTaught = true)).getValue(SetupStep.TEACH_NAME))
    }

    @Test
    fun theAgentsTwoOptionalStepsAreDoneWithNotificationAccessAndOnceTheSuggestionsWereReviewed() {
        fun state(status: SetupStatus, step: SetupStep) = SetupChecklist.states(status).getValue(step)

        assertEquals(StepState.OPTIONAL, state(nothingSetUp, SetupStep.NOTIFICATION_ACCESS))
        assertEquals(StepState.DONE, state(nothingSetUp.copy(notificationAccess = true), SetupStep.NOTIFICATION_ACCESS))
        assertEquals(StepState.OPTIONAL, state(nothingSetUp, SetupStep.AGENT_FREE_APPS))
        assertEquals(StepState.DONE, state(nothingSetUp.copy(agentFreeReviewed = true), SetupStep.AGENT_FREE_APPS))
    }

    @Test
    fun theProviderStepIsDoneWhenTheDefaultProfileCanBeUsed() {
        fun state(status: SetupStatus) = SetupChecklist.states(status).getValue(SetupStep.PROVIDER)

        assertEquals(StepState.TO_DO, state(nothingSetUp))
        assertEquals(StepState.DONE, state(nothingSetUp.copy(providerReady = true)))
    }

    @Test
    fun thePermissionStepNeedsBothPermissions() {
        fun state(status: SetupStatus) = SetupChecklist.states(status).getValue(SetupStep.MICROPHONE_AND_NOTIFICATIONS)

        assertEquals(StepState.TO_DO, state(nothingSetUp.copy(microphoneAllowed = true)))
        assertEquals(StepState.TO_DO, state(nothingSetUp.copy(notificationsAllowed = true)))
        assertEquals(StepState.DONE, state(nothingSetUp.copy(microphoneAllowed = true, notificationsAllowed = true)))
    }

    @Test
    fun theServiceAndBatteryStepsAreDoneWhenSetUp() {
        val states = SetupChecklist.states(nothingSetUp.copy(serviceOn = true, batteryUnrestricted = true))

        assertEquals(StepState.DONE, states.getValue(SetupStep.ACCESSIBILITY_SERVICE))
        assertEquals(StepState.DONE, states.getValue(SetupStep.BATTERY))
    }

    @Test
    fun aServiceThatIsOnButDoesNotRunNeedsAttention() {
        fun state(status: SetupStatus) = SetupChecklist.states(status).getValue(SetupStep.ACCESSIBILITY_SERVICE)

        // As after "Stop app": Android's setting names the service, but Android does not run it (prototype P2).
        assertEquals(StepState.WARNING, state(nothingSetUp.copy(serviceEnabled = true)))
        assertEquals(StepState.DONE, state(nothingSetUp.copy(serviceOn = true, serviceEnabled = true)))
        assertEquals(StepState.TO_DO, state(nothingSetUp))
    }

    @Test
    fun restrictedBatteryUseNeedsAttention() {
        fun state(status: SetupStatus) = SetupChecklist.states(status).getValue(SetupStep.BATTERY)

        // Android then stops listening in the background, also when Kestrel ignores the battery optimisations.
        assertEquals(StepState.WARNING, state(nothingSetUp.copy(batteryRestricted = true)))
        assertEquals(StepState.WARNING, state(nothingSetUp.copy(batteryRestricted = true, batteryUnrestricted = true)))
        assertEquals(StepState.TO_DO, state(nothingSetUp))
    }

    @Test
    fun voiceAccessBesideKestrelIsAWarning() {
        fun state(status: SetupStatus) = SetupChecklist.states(status).getValue(SetupStep.VOICE_ACCESS)

        assertEquals(StepState.WARNING, state(nothingSetUp.copy(voiceAccessOn = true, serviceOn = true)))
        assertEquals(StepState.OPTIONAL, state(nothingSetUp.copy(voiceAccessOn = true)))
    }

    @Test
    fun theCallStepIsDoneWithBothPhonePermissions() {
        fun state(status: SetupStatus) = SetupChecklist.states(status).getValue(SetupStep.CALLS)

        assertEquals(StepState.OPTIONAL, state(nothingSetUp))
        assertEquals(StepState.DONE, state(nothingSetUp.copy(callsAllowed = true)))
    }

    @Test
    fun theAssistantStepFollowsTheRole() {
        fun state(status: SetupStatus) = SetupChecklist.states(status).getValue(SetupStep.DEFAULT_ASSISTANT)

        assertEquals(StepState.OPTIONAL, state(nothingSetUp))
        assertEquals(StepState.DONE, state(nothingSetUp.copy(assistantRole = true)))
    }

    @Test
    fun theModelStepIsDoneOnlyWhenEveryModelIsReady() {
        fun state(status: SetupStatus) = SetupChecklist.states(status).getValue(SetupStep.COPY_MODELS)
        val voice = Model("tts", Engine.TTS, "Voice", "MIT", "https://example.org", emptyList())
        val speech = Model("asr", Engine.ASR, "Speech", "CC-BY-4.0", "https://example.org", emptyList())
        val ready = ModelStatus(voice, emptyList(), emptyList())

        // Kestrel has not checked the files yet, or could not check them.
        assertEquals(StepState.TO_DO, state(nothingSetUp))
        assertEquals(StepState.TO_DO, state(nothingSetUp.copy(models = ModelCheck.Failed)))
        assertEquals(
            StepState.TO_DO,
            state(nothingSetUp.copy(models = ModelCheck.Done(listOf(ready, ModelStatus(speech, listOf("a"), emptyList()))))),
        )
        assertEquals(
            StepState.TO_DO,
            state(nothingSetUp.copy(models = ModelCheck.Done(listOf(ready, ModelStatus(speech, emptyList(), listOf("a")))))),
        )
        assertEquals(
            StepState.DONE,
            state(nothingSetUp.copy(models = ModelCheck.Done(listOf(ready, ModelStatus(speech, emptyList(), emptyList()))))),
        )
    }

    @Test
    fun theModelStepWaitsForKokoroWhenTheOwnerChoseItForTheDownload() {
        val voice = Model("tts", Engine.TTS, "Voice", "MIT", "https://example.org", listOf(ModelFile("tts/a.onnx", 1, "0".repeat(64))))
        val kokoro = Model(
            "tts-kokoro", Engine.TTS, "Kokoro", "Apache-2.0", "https://example.org",
            listOf(ModelFile("tts-kokoro/model.onnx", 1, "0".repeat(64))), optional = true,
        )
        val absent = ModelStatus(kokoro, missing = listOf("tts-kokoro/model.onnx"), damaged = emptyList())
        val models = ModelCheck.Done(listOf(ModelStatus(voice, emptyList(), emptyList()), absent))
        fun state(status: SetupStatus) = SetupChecklist.states(status).getValue(SetupStep.COPY_MODELS)

        assertEquals(StepState.DONE, state(nothingSetUp.copy(models = models)))
        assertEquals(StepState.TO_DO, state(nothingSetUp.copy(models = models, kokoroWanted = true)))

        // A Kokoro download that stopped between Kokoro's files, after which the owner chose Piper.
        val twoFiles = kokoro.copy(files = kokoro.files + ModelFile("tts-kokoro/voices.bin", 1, "0".repeat(64)))
        val partial = ModelCheck.Done(
            listOf(ModelStatus(voice, emptyList(), emptyList()), ModelStatus(twoFiles, listOf("tts-kokoro/voices.bin"), emptyList())),
        )
        assertEquals(StepState.DONE, state(nothingSetUp.copy(models = partial)))
        assertEquals(StepState.TO_DO, state(nothingSetUp.copy(models = partial, kokoroWanted = true)))
    }

    @Test
    fun aVoiceIsReadyWhenTheModelsThatItNeedsAreOnThePhone() {
        val voice = Model("tts", Engine.TTS, "Voice", "MIT", "https://example.org", listOf(ModelFile("tts/a.onnx", 1, "0".repeat(64))))
        val kokoro = Model(
            "tts-kokoro", Engine.TTS, "Kokoro", "Apache-2.0", "https://example.org",
            listOf(ModelFile("tts-kokoro/model.onnx", 1, "0".repeat(64))), optional = true,
        )
        val readyVoice = ModelStatus(voice, emptyList(), emptyList())
        val missingVoice = ModelStatus(voice, listOf("tts/a.onnx"), emptyList())
        val readyKokoro = ModelStatus(kokoro, emptyList(), emptyList())
        val absentKokoro = ModelStatus(kokoro, listOf("tts-kokoro/model.onnx"), emptyList())

        assertTrue(SetupChecklist.voiceReady(ModelCheck.Done(listOf(readyVoice, absentKokoro)), VoiceChoice.PIPER))
        assertFalse(SetupChecklist.voiceReady(ModelCheck.Done(listOf(readyVoice, absentKokoro)), VoiceChoice.KOKORO))
        assertTrue(SetupChecklist.voiceReady(ModelCheck.Done(listOf(readyVoice, readyKokoro)), VoiceChoice.KOKORO))
        assertFalse(SetupChecklist.voiceReady(ModelCheck.Done(listOf(missingVoice, readyKokoro)), VoiceChoice.PIPER))
        assertFalse(SetupChecklist.voiceReady(ModelCheck.Done(listOf(missingVoice, readyKokoro)), VoiceChoice.KOKORO))
        assertFalse(SetupChecklist.voiceReady(ModelCheck.Checking, VoiceChoice.PIPER))
    }

    @Test
    fun aModelCheckThatFailsIsReportedAndSaysSo() = runTest {
        val failure = IllegalStateException("The manifest cannot be read")
        val reported = mutableListOf<Exception>()

        val result = checkModelFiles({ throw failure }) { reported += it }

        assertEquals(ModelCheck.Failed, result)
        assertEquals(listOf<Exception>(failure), reported)
    }

    @Test
    fun aCancelledModelCheckIsNotAFailure() = runTest {
        val reported = mutableListOf<Exception>()

        // As when the owner leaves the page while the files are hashed.
        val thrown = runCatching { checkModelFiles({ throw CancellationException("The page closed") }) { reported += it } }

        assertTrue(thrown.exceptionOrNull() is CancellationException)
        assertTrue(reported.isEmpty())
    }

    @Test
    fun anOptionalModelThatIsNotOnThePhoneLeavesTheModelStepDone() {
        val voice = Model("tts", Engine.TTS, "Voice", "MIT", "https://example.org", listOf(ModelFile("tts/a.onnx", 1, "0".repeat(64))))
        val kokoro = Model(
            "tts-kokoro", Engine.TTS, "Kokoro", "Apache-2.0", "https://example.org",
            listOf(ModelFile("tts-kokoro/model.onnx", 1, "0".repeat(64))), optional = true,
        )
        val absent = ModelStatus(kokoro, missing = listOf("tts-kokoro/model.onnx"), damaged = emptyList())
        val status = SetupStatus(
            serviceOn = false,
            microphoneAllowed = false,
            notificationsAllowed = false,
            batteryUnrestricted = false,
            voiceAccessOn = false,
            models = ModelCheck.Done(listOf(ModelStatus(voice, emptyList(), emptyList()), absent)),
        )

        assertEquals(StepState.DONE, SetupChecklist.states(status).getValue(SetupStep.COPY_MODELS))
    }

    // Design 10.1 of sub-project 7: the conversation screen's banner names the first step that is to do or needs attention, and
    // what Kestrel needs comes before what is optional.
    @Test
    fun theNextStepIsTheFirstThatIsToDoOrNeedsAttention() {
        assertEquals(SetupStep.COPY_MODELS, SetupChecklist.next(SetupChecklist.states(nothingSetUp)))
        val optionalOnly = SetupStep.entries.associateWith { if (it == SetupStep.CALLS) StepState.OPTIONAL else StepState.DONE }
        assertNull(SetupChecklist.next(optionalOnly))
        assertEquals(SetupStep.VOICE_ACCESS, SetupChecklist.next(optionalOnly + (SetupStep.VOICE_ACCESS to StepState.WARNING)))
        assertEquals(SetupStep.PROVIDER, SetupChecklist.next(optionalOnly + (SetupStep.PROVIDER to StepState.TO_DO) + (SetupStep.VOICE_ACCESS to StepState.WARNING)))
    }
}
