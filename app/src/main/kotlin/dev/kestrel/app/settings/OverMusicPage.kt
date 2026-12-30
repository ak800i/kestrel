package dev.kestrel.app.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.kestrel.app.R
import dev.kestrel.app.listen.ComparisonProblem
import dev.kestrel.app.listen.ComparisonState
import dev.kestrel.app.listen.FilterNow
import dev.kestrel.app.listen.HearingNow
import dev.kestrel.app.listen.ListeningOptions
import dev.kestrel.app.listen.SoundCase
import dev.kestrel.app.listen.SoundComparing
import dev.kestrel.app.listen.SoundComparison
import dev.kestrel.voice.listen.MicrophoneWay

/** The page's entry on the home page, which says whether it is on. */
@Composable
internal fun OverMusicEntry(data: SettingsData, onOpen: () -> Unit) {
    val options by data.listening.collectAsState(initial = null)
    val summary = options?.let { stringResource(if (it.overMedia) R.string.over_music_on else R.string.over_music_off) }
    PageEntry(stringResource(R.string.settings_over_music), summary.orEmpty(), onOpen)
}

/**
 * The page "Hearing you over music" (design spec, sections 8.11 and 15): how Kestrel hears the owner while the phone's own
 * loudspeaker plays, which way is in use right now, and the comparison of the four settings.
 * [onAction] opens Android's question for the phone's own sound, only when he turns the filter on while Kestrel listens, or at
 * its button.
 */
@Composable
internal fun OverMusicPage(data: SettingsData, onAction: (SetupAction) -> Unit, onBack: () -> Unit) {
    val (options, change) = listeningEdits(data)
    val kestrelOn by data.kestrelOn.collectAsState(initial = false)
    val allowed by data.soundAllowed.collectAsState(initial = false)
    PageHeader(stringResource(R.string.settings_over_music), onBack)
    Text(stringResource(R.string.over_music_intro), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium)
    OptionSwitch(R.string.over_music_call, R.string.over_music_call_detail, options?.callMicrophone) { on ->
        change { it.copy(callMicrophone = on) }
    }
    OptionSwitch(R.string.over_music_filter, R.string.over_music_filter_detail, options?.filterMedia) { on ->
        change { it.copy(filterMedia = on) }
        // He asked for it, so Android's question is no surprise.
        if (on && kestrelOn && !allowed) onAction(SetupAction.MEDIA_SOUND)
    }
    Text(stringResource(R.string.over_music_filter_privacy), Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodyMedium)
    if (options?.filterMedia == true && !allowed) {
        Text(
            stringResource(if (kestrelOn) R.string.over_music_filter_asks else R.string.over_music_filter_kestrel_off),
            Modifier.padding(top = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodyMedium,
        )
    }
    // Also with the filter off, for the comparison.
    if (kestrelOn && !allowed) {
        Button(onClick = { onAction(SetupAction.MEDIA_SOUND) }, Modifier.padding(top = 8.dp)) { Text(stringResource(R.string.over_music_filter_allow)) }
    }
    SectionTitle(stringResource(R.string.over_music_now))
    HearingNowLine(data)
    data.soundComparison?.let { Comparison(it, allowed) }
}

/** The four settings side by side: how many names Kestrel heard with each, and what the owner should say now. */
@Composable
private fun Comparison(comparison: SoundComparing, allowed: Boolean) {
    val state by comparison.state.collectAsState()
    val running = state.case != null
    val view = LocalView.current
    DisposableEffect(running) {
        view.keepScreenOn = running
        onDispose { view.keepScreenOn = false }
    }
    DisposableEffect(comparison) { onDispose { comparison.end() } }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { comparison.end() }
    SectionTitle(stringResource(R.string.over_music_compare))
    Text(stringResource(R.string.over_music_compare_detail, SoundComparison.NAMES), style = MaterialTheme.typography.bodyMedium)
    if (!allowed) Text(stringResource(R.string.over_music_compare_allow), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium)
    Column(Modifier.padding(vertical = 8.dp)) { SoundCase.entries.forEach { CaseRow(it, state) } }
    val spoken = Modifier.padding(vertical = 8.dp).semantics { liveRegion = LiveRegionMode.Polite }
    if (running) {
        val prompt = if (state.say > 0) stringResource(R.string.over_music_say, state.say, SoundComparison.NAMES) else stringResource(R.string.over_music_wait)
        Text(prompt, spoken, style = MaterialTheme.typography.headlineSmall)
        TextButton(onClick = comparison::end) { Text(stringResource(R.string.name_stop)) }
    } else {
        state.problem?.let { Text(stringResource(problemText(it)), spoken, style = MaterialTheme.typography.bodyMedium) }
        Button(onClick = comparison::start) { Text(stringResource(R.string.over_music_compare_start)) }
    }
}

@Composable
private fun CaseRow(case: SoundCase, state: ComparisonState) {
    val count = when {
        case in state.heard -> state.heard[case]?.let { stringResource(R.string.over_music_heard, it, SoundComparison.NAMES) } ?: stringResource(R.string.over_music_no_help)
        case == state.case -> stringResource(R.string.over_music_counting)
        else -> "–"
    }
    // One element, so that a screen reader says the setting with its count.
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp).semantics(mergeDescendants = true) {}) {
        Text(stringResource(CASES.getValue(case)), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Text(count, style = MaterialTheme.typography.bodyLarge)
    }
}

private val CASES = mapOf(
    SoundCase.BOTH_OFF to R.string.over_music_case_off,
    SoundCase.CALL_MICROPHONE to R.string.over_music_case_call,
    SoundCase.FILTER to R.string.over_music_case_filter,
    SoundCase.BOTH_ON to R.string.over_music_case_both,
)

@StringRes
private fun problemText(problem: ComparisonProblem): Int = when (problem) {
    ComparisonProblem.NOTHING_PLAYS -> R.string.over_music_compare_silent
    ComparisonProblem.BUSY -> R.string.name_busy
    ComparisonProblem.FAILED -> R.string.over_music_compare_ended
}

/** Which way is in use right now, on this page and, while one is on, beside the lesson that the owner compares with. */
@Composable
internal fun HearingNowLine(data: SettingsData) {
    val now by data.hearingNow.collectAsState(initial = HearingNow())
    val options by data.listening.collectAsState(initial = null)
    val off = options?.overMedia == false && !now.plays
    Text(
        (if (off && now.recording) listOf(R.string.over_music_both_off) else hearingTexts(now)).map { stringResource(it, now.reduction) }.joinToString(" "),
        Modifier.padding(top = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodyMedium,
    )
}

/** What the page says of [now]: how the filter stands while it is on, and then how the microphone records. */
internal fun hearingTexts(now: HearingNow): List<Int> = when {
    !now.recording -> listOf(R.string.over_music_not_recording)
    !now.plays -> listOf(R.string.over_music_nothing_plays)
    else -> listOfNotNull(R.string.over_music_plays, filterText(now), wayText(now))
}

@StringRes
private fun filterText(now: HearingNow): Int? = when (now.filter) {
    FilterNow.OFF -> null
    FilterNow.ASKS -> R.string.over_music_filter_needs_yes
    FilterNow.STARTS -> R.string.over_music_filter_starts
    FilterNow.WORKS -> if (now.reduction > 0) R.string.over_music_filter_works else R.string.over_music_filter_searches
    FilterNow.SILENT -> R.string.over_music_filter_silent
    FilterNow.FAILED -> R.string.over_music_filter_failed
}

// While the filter works, the usual recording is a part of it and needs no word.
@StringRes
private fun wayText(now: HearingNow): Int? = when {
    now.way == MicrophoneWay.CALL -> R.string.over_music_call_now
    now.filter == FilterNow.WORKS || now.filter == FilterNow.STARTS -> null
    now.refused -> R.string.over_music_call_refused
    else -> R.string.over_music_usual
}

/** Whether the owner turned a way to hear him over the phone's sound on. */
internal val ListeningOptions.overMedia: Boolean get() = callMicrophone || filterMedia
