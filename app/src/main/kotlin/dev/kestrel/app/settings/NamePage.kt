package dev.kestrel.app.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.isSensitiveData
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.kestrel.app.R
import dev.kestrel.app.listen.CalledNames
import dev.kestrel.app.listen.NameAnswer
import dev.kestrel.app.listen.NameFailure
import dev.kestrel.app.listen.NameKnowledge
import dev.kestrel.app.listen.NameLessonState
import dev.kestrel.app.listen.NameMiss
import dev.kestrel.app.listen.NamePhase
import dev.kestrel.app.listen.NamePrompts
import dev.kestrel.app.listen.NameRefusal
import dev.kestrel.app.listen.NameResult
import dev.kestrel.app.listen.NameTeaching
import dev.kestrel.voice.OwnNames
import dev.kestrel.voice.VoiceChoice
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

/** The page's entry on the home page, which says how Kestrel hears its name and when a new model made it forget. */
@Composable
internal fun NameEntry(teaching: NameTeaching, onOpen: () -> Unit) {
    val names by teaching.names.collectAsState(initial = null)
    PageEntry(stringResource(R.string.settings_name), names?.let { summary(it.taught) }.orEmpty(), onOpen)
}

/**
 * The page "Teach Kestrel your voice" (design spec, sections 8.3 and 15): the owner says the name and a few sentences without
 * it, Kestrel learns on the phone what makes it hear him, and says how it went and why it missed a try. He can also give
 * Kestrel another name, which the lesson then teaches. While a way to hear him over the phone's sound is on, a lesson shows
 * whether it is in use, so that he can compare (section 8.11). A lesson ends, with its recordings, when the page or the app goes away.
 */
@Composable
internal fun NamePage(teaching: NameTeaching, data: SettingsData, status: SetupStatus, onAction: (SetupAction) -> Unit, onCompare: () -> Unit, onBack: () -> Unit) {
    val lesson by teaching.lesson.collectAsState()
    val names by teaching.names.collectAsState(initial = null)
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    val running = lesson.phase != NamePhase.OFF
    DisposableEffect(running) {
        view.keepScreenOn = running
        onDispose { view.keepScreenOn = false }
    }
    DisposableEffect(teaching) { onDispose { teaching.end() } }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { teaching.end() }
    val forget = { scope.launch(start = CoroutineStart.UNDISPATCHED) { teaching.forget() }.let { } }
    PageHeader(stringResource(R.string.settings_name), onBack)
    val options by data.listening.collectAsState(initial = null)
    if (running && options?.overMedia == true) HearingNowLine(data)
    when (lesson.phase) {
        NamePhase.OFF -> Start(teaching, lesson.failure, names, status, onAction, forget)
        NamePhase.LOADING -> Waiting(R.string.name_loading)
        NamePhase.TEACHING -> Teaching(teaching, lesson)
        NamePhase.LEARNING -> Waiting(R.string.name_learning)
        NamePhase.CHECKING -> {
            Checking(teaching, lesson, forget)
            TextButton(onClick = onCompare) { Text(stringResource(R.string.over_music_compare)) }
        }
    }
}

@Composable
private fun Start(
    teaching: NameTeaching,
    failure: NameFailure?,
    names: CalledNames?,
    status: SetupStatus,
    onAction: (SetupAction) -> Unit,
    onForget: () -> Unit,
) {
    failure?.let { Body(stringResource(if (it == NameFailure.BUSY) R.string.name_busy else R.string.name_failed), spoken = true) }
    val taught = names?.taught ?: NameKnowledge.Defaults
    if (taught != NameKnowledge.Defaults) Body(summary(taught))
    Body(stringResource(R.string.name_intro, names?.shown ?: CalledNames.KESTREL), sensitive = names?.own != null)
    Body(stringResource(R.string.name_privacy))
    val ready = SetupChecklist.voiceReady(status.models, VoiceChoice.PIPER)
    if (!status.microphoneAllowed) {
        Body(stringResource(R.string.name_needs_microphone))
        Button(onClick = { onAction(SetupAction.PERMISSIONS) }) { Text(stringResource(R.string.name_allow_microphone)) }
    } else if (!ready && status.models != ModelCheck.Checking) {
        Body(stringResource(R.string.name_needs_models))
    }
    val enabled = status.microphoneAllowed && ready
    Button(onClick = { teaching.start(teach = true) }, Modifier.padding(top = 8.dp), enabled = enabled) { Text(stringResource(R.string.name_start)) }
    OutlinedButton(onClick = { teaching.start(teach = false) }, Modifier.padding(top = 8.dp), enabled = enabled) { Text(stringResource(R.string.name_check)) }
    if (names != null) OtherName(teaching, names, enabled = ready)
    if (taught != NameKnowledge.Defaults || names?.own != null) {
        TextButton(onClick = onForget, Modifier.padding(top = 8.dp)) { Text(stringResource(R.string.name_defaults)) }
    }
}

/** "Call it by another name": the measured suggestions, a field for any other name, and why Kestrel refused one. */
@Composable
private fun OtherName(teaching: NameTeaching, names: CalledNames, enabled: Boolean) {
    val scope = rememberCoroutineScope()
    // Not kept across a process, so that the name stands nowhere but in the encrypted settings.
    var typed by remember { mutableStateOf("") }
    var refusal by remember { mutableStateOf<NameRefusal?>(null) }
    val call = { name: String ->
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            refusal = teaching.call(name)
            if (refusal == null) typed = ""
        }.let { }
    }
    SectionTitle(stringResource(R.string.name_other))
    Body(stringResource(R.string.name_other_detail))
    val pending by teaching.pending.collectAsState()
    val own = names.own
    if (own != null) {
        Body(stringResource(if (pending) R.string.name_other_soon else R.string.name_other_now, own), spoken = true, sensitive = true)
        if (names.place) Body(stringResource(R.string.name_other_place, own), sensitive = true)
    } else if (pending) {
        Body(stringResource(R.string.name_defaults_soon), spoken = true)
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (name in OwnNames.SUGGESTED.map { it.replaceFirstChar(Char::uppercase) }) {
            val chosen = name == names.own
            FilterChip(
                selected = chosen,
                onClick = { call(name) },
                label = { Text(name) },
                modifier = Modifier.semantics { if (chosen) isSensitiveData = true },
                enabled = enabled,
            )
        }
    }
    OutlinedTextField(
        value = typed,
        onValueChange = {
            typed = it
            refusal = null
        },
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp).semantics { isSensitiveData = true },
        label = { Text(stringResource(R.string.name_other_field)) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(KeyboardCapitalization.Words, autoCorrectEnabled = false),
    )
    refusal?.let { Body(stringResource(refusalText(it)), spoken = true) }
    OutlinedButton(onClick = { call(typed) }, Modifier.padding(top = 8.dp), enabled = enabled && typed.isNotBlank()) {
        Text(stringResource(R.string.name_other_use))
    }
}

private fun refusalText(refusal: NameRefusal): Int = when (refusal) {
    NameRefusal.NOT_ONE_WORD -> R.string.name_refused_word
    NameRefusal.TOO_SHORT -> R.string.name_refused_short
    NameRefusal.TOO_LONG -> R.string.name_refused_long
    NameRefusal.KESTREL -> R.string.name_refused_kestrel
    NameRefusal.COMMAND -> R.string.name_refused_command
    NameRefusal.ORDINARY_WORD -> R.string.name_refused_ordinary
    NameRefusal.CONTACT -> R.string.name_refused_contact
    NameRefusal.NOT_SPELLABLE -> R.string.name_refused_spelling
    NameRefusal.FAILED -> R.string.name_refused_failed
}

@Composable
private fun Waiting(text: Int) {
    Body(stringResource(text), spoken = true)
    LinearProgressIndicator(Modifier.fillMaxWidth())
}

@Composable
private fun Teaching(teaching: NameTeaching, lesson: NameLessonState) {
    val prompt = lesson.prompt ?: return
    val done = lesson.answers.size
    SectionTitle(stringResource(if (prompt.named) R.string.name_part_named else R.string.name_part_unnamed))
    Text(stringResource(R.string.name_progress, done + 1, NamePrompts.COUNT), style = MaterialTheme.typography.bodyMedium)
    LinearProgressIndicator(progress = { done.toFloat() / NamePrompts.COUNT }, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
    Text(stringResource(R.string.name_say), style = MaterialTheme.typography.bodyLarge)
    Text(
        "\"${prompt.text}\"",
        Modifier.semantics {
            liveRegion = LiveRegionMode.Polite
            if (lesson.name != CalledNames.KESTREL) isSensitiveData = true
        },
        style = MaterialTheme.typography.headlineMedium,
    )
    Sounds(lesson)
    lesson.answers.lastOrNull()?.let { Answer(it, named = done <= NamePrompts.NAMED) }
    Row(Modifier.padding(top = 16.dp)) {
        Button(onClick = teaching::again, enabled = done > 0) { Text(stringResource(R.string.name_again)) }
        TextButton(onClick = teaching::end, Modifier.padding(start = 8.dp)) { Text(stringResource(R.string.name_stop)) }
    }
}

@Composable
private fun Checking(teaching: NameTeaching, lesson: NameLessonState, onForget: () -> Unit) {
    lesson.result?.let { Result(it, kestrel = lesson.name == CalledNames.KESTREL) }
    SectionTitle(stringResource(R.string.name_try_it))
    Body(stringResource(R.string.name_try_it_detail, lesson.name), sensitive = lesson.name != CalledNames.KESTREL)
    Sounds(lesson)
    lesson.check?.let { Answer(it, named = true) }
    Button(onClick = teaching::end, Modifier.padding(top = 16.dp)) { Text(stringResource(R.string.name_done)) }
    OutlinedButton(onClick = { teaching.start(teach = true) }, Modifier.padding(top = 8.dp)) {
        Text(stringResource(if (lesson.result != null) R.string.name_try_again else R.string.setup_open_name))
    }
    TextButton(onClick = onForget, Modifier.padding(top = 8.dp)) { Text(stringResource(R.string.name_defaults)) }
}

/** What the microphone gave besides the tries. */
@Composable
private fun Sounds(lesson: NameLessonState) {
    if (lesson.blocked) Body(stringResource(R.string.name_blocked), spoken = true)
    if (lesson.faint) Body(stringResource(R.string.name_faint), spoken = true)
}

@Composable
private fun Result(result: NameResult, kestrel: Boolean) {
    SectionTitle(stringResource(R.string.name_result))
    val (before, after) = result.before to result.after
    Body(stringResource(R.string.name_result_counts, before.listening, before.tries, after.listening), spoken = true)
    Body(stringResource(R.string.name_result_paused, before.paused, after.paused))
    when {
        before.paused == before.tries -> Body(stringResource(R.string.name_result_nothing))
        after == before -> Body(stringResource(R.string.name_result_same))
    }
    if (result.name.words.isNotEmpty()) Body(stringResource(R.string.name_result_words, quoted(result.name.words)), sensitive = true)
    if (result.ordinary.isNotEmpty()) Body(stringResource(R.string.name_result_ordinary, quoted(result.ordinary)), sensitive = true)
    if (result.falseAlarms > 0) Body(stringResource(R.string.name_result_false, result.falseAlarms))
    // Fewer than three tries in four would still annoy him every day.
    if (after.listening * 4 < after.tries * 3) {
        if (kestrel) Body(stringResource(R.string.name_result_rename))
        Body(stringResource(R.string.name_result_poor))
    }
}

/** What Kestrel made of a try, with the name or without it, and why it missed the name. */
@Composable
private fun Answer(answer: NameAnswer, named: Boolean) {
    val word = answer.word.orEmpty()
    val text = when {
        !named -> stringResource(if (answer.heard) R.string.name_other_wrong else R.string.name_other_right)
        answer.heard -> stringResource(if (answer.paused) R.string.name_heard else R.string.name_heard_listening)
        else -> when (answer.miss) {
            NameMiss.TOO_QUIET -> stringResource(R.string.name_missed_quiet)
            NameMiss.ORDINARY_WORD -> stringResource(R.string.name_missed_ordinary, word)
            NameMiss.OTHER_WORD -> stringResource(R.string.name_missed_other, word)
            NameMiss.NO_WORDS, null -> stringResource(R.string.name_missed_no_words)
        }
    }
    Body(text, spoken = true, sensitive = true)
}

/** A paragraph. [spoken]: a screen reader says it when it changes. [sensitive]: it may hold what the owner said. */
@Composable
private fun Body(text: String, spoken: Boolean = false, sensitive: Boolean = false) = Text(
    text,
    Modifier.padding(top = 8.dp).semantics {
        if (spoken) liveRegion = LiveRegionMode.Polite
        if (sensitive) isSensitiveData = true
    },
    style = MaterialTheme.typography.bodyLarge,
)

@Composable
private fun summary(knowledge: NameKnowledge): String = when (knowledge) {
    NameKnowledge.Defaults -> stringResource(R.string.name_not_taught)
    NameKnowledge.ModelChanged -> stringResource(R.string.name_model_changed)
    is NameKnowledge.Learned -> knowledge.name.let { stringResource(R.string.name_taught, it.before.listening, it.before.tries, it.after.listening) }
}

private fun quoted(words: Collection<String>): String = words.joinToString(", ") { "\"$it\"" }
