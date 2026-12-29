package dev.kestrel.app.settings

import dev.kestrel.voice.VoiceChoice
import dev.kestrel.voice.models.ModelDownloader
import dev.kestrel.voice.models.ModelStatus
import kotlinx.coroutines.CancellationException

/** The steps of the setup checklist, in order: what Kestrel needs first, and then what is optional (design spec, section 15). */
enum class SetupStep {
    COPY_MODELS,
    ACCESSIBILITY_SERVICE,
    MICROPHONE_AND_NOTIFICATIONS,
    BATTERY,
    PROVIDER,
    DEFAULT_ASSISTANT,
    CALLS,
    NOTIFICATION_ACCESS,
    AGENT_FREE_APPS,
    VOICE_ACCESS,
    FOLDER,
    TEACH_NAME,
}

/** Where a step of the setup checklist stands. */
enum class StepState {
    DONE,

    /** The owner still has to do the step. */
    TO_DO,

    /** The step is optional and not done. */
    OPTIONAL,

    /** Something needs the owner's attention, such as Voice Access running beside Kestrel. */
    WARNING,
}

/** What the settings pages know about the model files (design spec, section 8.10). */
sealed interface ModelCheck {
    /** Kestrel is checking them and has no result to show. */
    data object Checking : ModelCheck

    /** The last check failed. The pages say so, and the next page that opens checks again. */
    data object Failed : ModelCheck

    /** The result of the last check: one status per model, in the manifest's order. */
    data class Done(val statuses: List<ModelStatus>) : ModelCheck
}

/**
 * What Kestrel can find out about its own setup on the phone. [serviceOn]: Kestrel's accessibility service runs.
 * [models] is what Kestrel knows about the model files. [serviceEnabled]: Android's setting names the accessibility
 * service, also when Android does not run it, as after "Stop app" (prototype P2). [batteryRestricted]: the owner set
 * Kestrel's battery use to Restricted. [samsung]: the phone is a Samsung, whose battery settings also have "Never
 * sleeping apps". [callsAllowed]: Kestrel may read the phone state and answer calls (READ_PHONE_STATE and
 * ANSWER_PHONE_CALLS, section 8.7). [assistantRole]: Kestrel holds Android's assistant role (section 8.6).
 * [shortcutTarget] and [buttonTarget]: Android's accessibility settings name Kestrel as the target of the accessibility
 * shortcut, and of the accessibility button or gesture (section 8.6). [providerReady]: the default provider profile
 * exists, its credential exists, and its borrowed sign-in is not switched off (design D18 of sub-project 4).
 * [notificationAccess]: Kestrel's notification listener has Android's notification access, and [agentFreeReviewed]: the
 * owner has reviewed the suggested agent-free apps once (design D26 of sub-project 5). [kokoroWanted]: the owner chose
 * Kokoro for the download of the models, so its files must be on the phone too (release plan). [folderChosen]: the owner has
 * chosen Kestrel's folder (spec 22.4.1). [nameTaught]: he taught Kestrel his voice (spec 8.3). [bluetoothAllowed]: Kestrel may read a Bluetooth device's class (BLUETOOTH_CONNECT),
 * which tells earbuds from a speaker or a car (spec 8.4).
 * [allFiles] and [installerAllowed]: Android's two accesses of the file tools (D56), which the page "All files access" shows and no
 * step of the checklist asks for.
 */
data class SetupStatus(
    val serviceOn: Boolean,
    val microphoneAllowed: Boolean,
    val notificationsAllowed: Boolean,
    val batteryUnrestricted: Boolean,
    val voiceAccessOn: Boolean,
    val models: ModelCheck = ModelCheck.Checking,
    val serviceEnabled: Boolean = serviceOn,
    val batteryRestricted: Boolean = false,
    val samsung: Boolean = false,
    val callsAllowed: Boolean = false,
    val assistantRole: Boolean = false,
    val shortcutTarget: Boolean = false,
    val buttonTarget: Boolean = false,
    val providerReady: Boolean = false,
    val notificationAccess: Boolean = false,
    val agentFreeReviewed: Boolean = false,
    val kokoroWanted: Boolean = false,
    val folderChosen: Boolean = false,
    val nameTaught: Boolean = false,
    val bluetoothAllowed: Boolean = false,
    val allFiles: Boolean = false,
    val installerAllowed: Boolean = false,
)

/** Decides the state of each step of the setup checklist (design spec, section 15). */
object SetupChecklist {
    fun states(status: SetupStatus): Map<SetupStep, StepState> = SetupStep.entries.associateWith { step ->
        when (step) {
            SetupStep.COPY_MODELS -> doneIf(modelsReady(status))
            SetupStep.PROVIDER -> doneIf(status.providerReady)
            // Design D26 of sub-project 5: optional, because the agent asks for notification access at its first use and the
            // shipped agent-free apps count without a review.
            SetupStep.NOTIFICATION_ACCESS -> if (status.notificationAccess) StepState.DONE else StepState.OPTIONAL
            SetupStep.AGENT_FREE_APPS -> if (status.agentFreeReviewed) StepState.DONE else StepState.OPTIONAL
            SetupStep.DEFAULT_ASSISTANT -> if (status.assistantRole) StepState.DONE else StepState.OPTIONAL
            SetupStep.CALLS -> if (status.callsAllowed) StepState.DONE else StepState.OPTIONAL
            // Spec 22.4.1: Kestrel works with its encrypted store alone; the folder only shows the files.
            SetupStep.FOLDER -> if (status.folderChosen) StepState.DONE else StepState.OPTIONAL
            SetupStep.TEACH_NAME -> if (status.nameTaught) StepState.DONE else StepState.OPTIONAL
            SetupStep.ACCESSIBILITY_SERVICE -> when {
                status.serviceOn -> StepState.DONE
                // Android's setting names the service, but Android does not run it, as after "Stop app" (prototype P2).
                status.serviceEnabled -> StepState.WARNING
                else -> StepState.TO_DO
            }
            SetupStep.MICROPHONE_AND_NOTIFICATIONS -> doneIf(status.microphoneAllowed && status.notificationsAllowed)
            SetupStep.BATTERY -> when {
                // Android then stops listening in the background (prototype P2).
                status.batteryRestricted -> StepState.WARNING
                status.batteryUnrestricted -> StepState.DONE
                else -> StepState.TO_DO
            }
            // Both apps would react to the same words.
            SetupStep.VOICE_ACCESS -> when {
                !status.voiceAccessOn -> StepState.DONE
                status.serviceOn -> StepState.WARNING
                else -> StepState.OPTIONAL
            }
        }
    }

    /**
     * The first step that is still to do or needs attention, or null: the conversation screen's banner names it (design 10.1
     * of sub-project 7).
     */
    fun next(states: Map<SetupStep, StepState>): SetupStep? =
        SetupStep.entries.firstOrNull { states[it] == StepState.TO_DO || states[it] == StepState.WARNING }

    private fun doneIf(done: Boolean) = if (done) StepState.DONE else StepState.TO_DO

    // An optional model that the owner did not choose, such as the Kokoro voice, is no problem, also when a download stopped
    // between its files; Kokoro counts when the owner chose it for the download (release plan).
    private fun modelsReady(status: SetupStatus): Boolean = modelsReady(status.models, status.kokoroWanted)

    /** Whether the files that [voice] needs, and every model that is not optional, are on the phone and intact. */
    fun voiceReady(models: ModelCheck, voice: VoiceChoice): Boolean = modelsReady(models, kokoroWanted = voice == VoiceChoice.KOKORO)

    private fun modelsReady(models: ModelCheck, kokoroWanted: Boolean): Boolean {
        val statuses = (models as? ModelCheck.Done)?.statuses ?: return false
        return statuses.all { it.ready || (it.model.optional && !(kokoroWanted && it.model.id == ModelDownloader.KOKORO_ID)) }
    }
}

/**
 * Checks the model files with [check] for the settings pages. A check that throws gives [ModelCheck.Failed], so that
 * the pages do not say "Checking…" for ever, and [report] gets the error, which it must log by its classes only (design
 * spec, section 13.5). A cancellation, such as the end of the page's scope, is thrown on.
 */
internal suspend fun checkModelFiles(check: suspend () -> List<ModelStatus>, report: (Exception) -> Unit): ModelCheck =
    try {
        ModelCheck.Done(check())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        report(e)
        ModelCheck.Failed
    }
