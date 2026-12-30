package dev.kestrel.app.settings

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.kestrel.app.R
import dev.kestrel.app.listen.VoiceOptionsSetting
import dev.kestrel.conversation.model.ConversationSettings
import dev.kestrel.voice.VoiceChoice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import java.util.Locale

/** The id of the Kokoro voice's model in models/manifest.json. */
private const val KOKORO_MODEL_ID = "tts-kokoro"

/**
 * The page "Voice and speech" (design spec, sections 8.2 and 15): the voice, Piper or Kokoro, the speed, and "Try it",
 * which speaks a fixed sentence with the choice on the page. Kokoro can be chosen only while its files are on the phone
 * and intact, as [status] says, and the page says when Kokoro did not load the last time that Kestrel turned on. A new
 * voice counts by itself once nothing needs the open session, which the page says until then, and a new speed at once. The sample has no keyword and no command, because Kestrel's
 * own listening hears it, and its echo filter knows the sample only when the voice session speaks it, with its own
 * voice.
 */
@Composable
internal fun VoicePage(data: SettingsData, status: SetupStatus, onAction: (SetupAction) -> Unit, onBack: () -> Unit) {
    val stored by data.voiceOptions.collectAsState(initial = null)
    val kokoroFailed by data.kokoroFailed.collectAsState(initial = false)
    val kokoroSlow by data.kokoroSlow.collectAsState(initial = null)
    val pending by data.voicePending.collectAsState(initial = false)
    val scope = rememberCoroutineScope()
    // The options as this page wrote them last, so that a second change builds on the first before the store reports it.
    var written by remember { mutableStateOf<VoiceOptionsSetting?>(null) }
    var trying by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var tooSlowToTry by remember { mutableStateOf(false) }
    // Null while the check runs or after it failed; then the page says nothing about Kokoro's files.
    val kokoro = (status.models as? ModelCheck.Done)?.statuses?.firstOrNull { it.model.id == KOKORO_MODEL_ID }
    val kokoroReady = kokoro?.ready == true
    PageHeader(stringResource(R.string.settings_voice), onBack)
    val current = written ?: stored ?: return
    val speed = current.options().speed

    // Stores the options in the order of the changes, also when the owner leaves the page at once, as the page
    // "Listening and activation" does. A failure of "Try it" belongs to the choice that was tried.
    fun change(options: VoiceOptionsSetting) {
        written = options
        failed = false
        tooSlowToTry = false
        scope.launch(start = CoroutineStart.UNDISPATCHED) { data.setVoiceOptions(options) }
    }

    SectionTitle(stringResource(R.string.voice_choice))
    VoiceRow(stringResource(R.string.voice_piper), current.voice == VoiceChoice.PIPER, enabled = true) {
        change(current.copy(voice = VoiceChoice.PIPER))
    }
    VoiceRow(stringResource(R.string.voice_kokoro), current.voice == VoiceChoice.KOKORO, enabled = kokoroReady) {
        change(current.copy(voice = VoiceChoice.KOKORO))
    }
    if (pending) Text(stringResource(R.string.voice_soon), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyMedium)
    when {
        kokoro == null || kokoro.ready -> Unit
        kokoro.absent -> Text(stringResource(R.string.voice_kokoro_missing), style = MaterialTheme.typography.bodySmall)
        else -> Text(stringResource(R.string.voice_kokoro_damaged), style = MaterialTheme.typography.bodySmall)
    }
    if (kokoroFailed && current.voice == VoiceChoice.KOKORO) {
        Text(stringResource(R.string.voice_kokoro_failed), style = MaterialTheme.typography.bodySmall)
    }
    // Plan 2E: Kestrel measured Kokoro's speed at its first load on this phone.
    kokoroSlow?.takeIf { current.voice == VoiceChoice.KOKORO }?.let { factor ->
        Text(
            stringResource(R.string.voice_kokoro_slow, String.format(Locale.ROOT, "%.2f", factor)),
            style = MaterialTheme.typography.bodySmall,
        )
    }
    SectionTitle(stringResource(R.string.voice_speed, speedText(speed)))
    Row {
        Button(onClick = { change(current.slower()) }, enabled = speed > VoiceOptionsSetting.SLOWEST) {
            Text(stringResource(R.string.voice_slower))
        }
        Button(onClick = { change(current.faster()) }, Modifier.padding(start = 8.dp), enabled = speed < VoiceOptionsSetting.FASTEST) {
            Text(stringResource(R.string.voice_faster))
        }
    }
    Button(
        onClick = {
            trying = true
            failed = false
            tooSlowToTry = false
            scope.launch {
                try {
                    data.tryVoice(current)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: KokoroTooSlowException) {
                    tooSlowToTry = true
                } catch (e: Exception) {
                    failed = true
                } finally {
                    trying = false
                }
            }
        },
        modifier = Modifier.padding(top = 16.dp),
        enabled = !trying,
    ) {
        Text(stringResource(if (trying) R.string.voice_trying else R.string.voice_try))
    }
    if (failed) Text(stringResource(R.string.voice_try_failed), style = MaterialTheme.typography.bodyMedium)
    if (tooSlowToTry) Text(stringResource(R.string.voice_try_kokoro_off), style = MaterialTheme.typography.bodyMedium)
    Text(stringResource(R.string.voice_counts), Modifier.padding(top = 16.dp), style = MaterialTheme.typography.bodyMedium)
    TalkingBack(data.conversations, status.bluetoothAllowed, onAction, data::setConversations)
}

/**
 * "Talking back" (spec 8.4 and 8.9): whether short sounds go with a spoken request, and whether Kestrel also speaks its
 * replies to typed requests, and its progress. Until
 * [bluetoothAllowed], turning the first on asks once, through [onAction], for the permission that tells earbuds from a
 * speaker or a car, and a hint with a button stays while it is on.
 */
@Composable
internal fun TalkingBack(
    settings: Flow<ConversationSettings>,
    bluetoothAllowed: Boolean,
    onAction: (SetupAction) -> Unit,
    write: suspend (ConversationSettings) -> Unit,
) {
    val stored by settings.collectAsState(initial = null)
    var written by remember { mutableStateOf<ConversationSettings?>(null) }
    val scope = rememberCoroutineScope()
    val shown = written ?: stored

    fun change(edit: (ConversationSettings) -> ConversationSettings) {
        val next = edit(written ?: stored ?: return)
        written = next
        scope.launch(start = CoroutineStart.UNDISPATCHED) { write(next) }
    }

    SectionTitle(stringResource(R.string.voice_talk_back))
    Text(stringResource(R.string.voice_talk_back_detail), style = MaterialTheme.typography.bodyMedium)
    OptionSwitch(R.string.voice_sounds, R.string.voice_sounds_detail, shown?.sounds) { on -> change { it.copy(sounds = on) } }
    OptionSwitch(R.string.voice_speak_typed, R.string.voice_speak_typed_detail, shown?.speakTypedReplies) { on ->
        change { it.copy(speakTypedReplies = on) }
        if (on && !bluetoothAllowed) onAction(SetupAction.EARBUDS_PERMISSION_ONCE)
    }
    if (shown?.speakTypedReplies == true && !bluetoothAllowed) {
        Text(stringResource(R.string.voice_earbuds_hint), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium)
        Button(onClick = { onAction(SetupAction.EARBUDS_PERMISSION) }) { Text(stringResource(R.string.voice_allow_nearby)) }
    }
    OptionSwitch(R.string.voice_speak_progress, R.string.voice_speak_progress_detail, shown?.speakProgress) { on ->
        change { it.copy(speakProgress = on) }
    }
}

/** A speed as the pages show it, such as "1.2". */
internal fun speedText(speed: Float): String = String.format(Locale.ROOT, "%.1f", speed)

@Composable
internal fun VoiceRow(label: String, selected: Boolean, enabled: Boolean, onSelect: () -> Unit) {
    // The whole row is one radio button, so that its label names it for Voice Access and TalkBack.
    Row(
        Modifier
            .fillMaxWidth()
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onSelect)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Text(label, Modifier.padding(start = 8.dp), style = MaterialTheme.typography.bodyLarge)
    }
}
