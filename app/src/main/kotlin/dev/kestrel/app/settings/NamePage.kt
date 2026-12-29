package dev.kestrel.app.settings

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.isSensitiveData
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.kestrel.app.R
import dev.kestrel.app.listen.NameAnswer
import dev.kestrel.app.listen.NameFailure
import dev.kestrel.app.listen.NameKnowledge
import dev.kestrel.app.listen.NameLessonState
import dev.kestrel.app.listen.NameMiss
import dev.kestrel.app.listen.NamePhase
import dev.kestrel.app.listen.NamePrompts
import dev.kestrel.app.listen.NameResult
import dev.kestrel.app.listen.NameTeaching
import dev.kestrel.voice.VoiceChoice
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

/** The page's entry on the home page, which says how Kestrel hears its name and when a new model made it forget. */
@Composable
internal fun NameEntry(teaching: NameTeaching, onOpen: () -> Unit) {
    val knowledge by teaching.knowledge.collectAsState(initial = null)
    PageEntry(stringResource(R.string.settings_name), knowledge?.let { summary(it) }.orEmpty(), onOpen)
}

/**
 * The page "Teach Kestrel your voice" (design spec, sections 8.3 and 15): the owner says the name and a few sentences without
 * it, Kestrel learns on the phone what makes it hear him, and says how it went and why it missed a try. A lesson ends, with
 * its recordings, when the page or the app goes away.
 */
@Composable
internal fun NamePage(teaching: NameTeaching, status: SetupStatus, onAction: (SetupAction) -> Unit, onBack: () -> Unit) {
    val lesson by teaching.lesson.collectAsState()
    val knowledge by teaching.knowledge.collectAsState(initial = null)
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
    when (lesson.phase) {
        NamePhase.OFF -> Start(teaching, lesson.failure, knowledge, status, onAction, forget)
        NamePhase.LOADING -> Waiting(R.string.name_loading)
        NamePhase.TEACHING -> Teaching(teaching, lesson)
        NamePhase.LEARNING -> Waiting(R.string.name_learning)
        NamePhase.CHECKING -> Checking(teaching, lesson, forget)
    }
}

@Composable
private fun Start(
    teaching: NameTeaching,
    failure: NameFailure?,
    knowledge: NameKnowledge?,
    status: SetupStatus,
    onAction: (SetupAction) -> Unit,
    onForget: () -> Unit,
) {
    failure?.let { Body(stringResource(if (it == NameFailure.BUSY) R.string.name_busy else R.string.name_failed), spoken = true) }
    if (knowledge != null && knowledge != NameKnowledge.Defaults) Body(summary(knowledge))
    Body(stringResource(R.string.name_intro))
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
    if (knowledge != null && knowledge != NameKnowledge.Defaults) {
        TextButton(onClick = onForget, Modifier.padding(top = 8.dp)) { Text(stringResource(R.string.name_defaults)) }
    }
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
    Text(stringResource(R.string.name_progress, done + 1, NamePrompts.ALL.size), style = MaterialTheme.typography.bodyMedium)
    LinearProgressIndicator(progress = { done.toFloat() / NamePrompts.ALL.size }, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
    Text(stringResource(R.string.name_say), style = MaterialTheme.typography.bodyLarge)
    Text("\"${prompt.text}\"", Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.headlineMedium)
    Sounds(lesson)
    lesson.answers.lastOrNull()?.let { Answer(it, named = NamePrompts.ALL[done - 1].named) }
    Row(Modifier.padding(top = 16.dp)) {
        Button(onClick = teaching::again, enabled = done > 0) { Text(stringResource(R.string.name_again)) }
        TextButton(onClick = teaching::end, Modifier.padding(start = 8.dp)) { Text(stringResource(R.string.name_stop)) }
    }
}

@Composable
private fun Checking(teaching: NameTeaching, lesson: NameLessonState, onForget: () -> Unit) {
    lesson.result?.let { Result(it) }
    SectionTitle(stringResource(R.string.name_try_it))
    Body(stringResource(R.string.name_try_it_detail))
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
private fun Result(result: NameResult) {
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
    if (after.listening * 4 < after.tries * 3) Body(stringResource(R.string.name_result_poor))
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
