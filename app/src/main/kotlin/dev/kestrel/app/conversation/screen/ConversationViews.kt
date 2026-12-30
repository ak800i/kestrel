package dev.kestrel.app.conversation.screen

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.FocusState
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isSensitiveData
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.kestrel.agent.port.ModelChoice
import dev.kestrel.app.R
import dev.kestrel.app.conversation.CardButton
import dev.kestrel.app.conversation.CardChoice
import dev.kestrel.app.conversation.CardWord
import dev.kestrel.app.conversation.OwnerCard
import dev.kestrel.app.listen.CalledNames
import dev.kestrel.app.providers.GoneModel
import dev.kestrel.app.settings.ModeChoice
import dev.kestrel.app.settings.Replacement
import dev.kestrel.app.settings.UseInstead
import dev.kestrel.app.settings.roleTitle
import dev.kestrel.conversation.channel.QuestionKind
import dev.kestrel.conversation.model.ChannelAnswer
import dev.kestrel.customization.skills.SkillChoice
import dev.kestrel.safety.Mode
import dev.kestrel.screen.overlay.CARD_ARMING_MILLIS
import kotlinx.coroutines.delay

/** The conversation screen's field, by which the device tests find it. */
internal const val FIELD_TAG = "conversation-field"

/** What the conversation screen's buttons do; `ConversationApp` gives them. */
internal class ConversationActions(
    val send: () -> Unit,
    val speak: () -> Unit,
    val stop: () -> Unit,
    val continueGoal: () -> Unit,
    val cancel: () -> Unit,
    val newConversation: () -> Unit,
    val settings: () -> Unit,
    val past: () -> Unit,
    val customizations: () -> Unit,
    val review: () -> Unit,
    val setup: () -> Unit,
    val showApp: () -> Unit,
    val choose: (OwnerCard, CardChoice) -> Unit,
    val chooseModel: (ModelChoice) -> Unit,
    val openPicker: () -> Unit,
    val toggleListening: () -> Unit = {},
    val safety: () -> Unit = {},
    val useInstead: (GoneModel) -> Unit = {},
    val profiles: () -> Unit = {},
)

/**
 * The conversation screen (design 10.1 of sub-project 7; spec 22.2), drawn from [ui]: the top bar with "New conversation"
 * and the menu, which holds the model picker with the conversation's [total] and starts or pauses
 * listening as the Quick Settings tile does; whether Kestrel listens, with the safety mode and test mode ([talk]); the banner with
 * the setup checklist's next step ([nextStep], its title's string) while it is not done; a card for each of the default
 * profile's models that its provider no longer has ([gone]), with the one that Kestrel suggests; "N changes to review" while [reviewCount] candidates wait (plan 8D); the
 * [transcript], whose last item is the open question's or hand-over's
 * card; the bar of the open task, with what it does now and Stop, or why it is paused and Stop and Continue; and the field
 * with Send and Speak, beside which the screen says what the next message does ([ScreenUi.sends]). Every button is a Material
 * button with its own label, so that Voice Access and TalkBack can name it.
 *
 * The screen owns its field, and with it the one way in which "Reply…" puts the keyboard on the field: the function that
 * it gives the [transcript] for the cards there ([FieldFocus.raiseKeyboard]), which focuses the field and shows the
 * keyboard, also when the field kept its focus after Back closed the keyboard. A [reply] from outside the screen's cards,
 * as the overlay's card or the past conversations' pages ask, calls the same function once, and then [onReplied]. The
 * field's focus is kept across a rotation, with its keyboard. The words are the screen's caller's ([field] and [onField]);
 * a text that the caller puts there, as the `/` list's tap does, takes the cursor to its end. While the field holds `/`
 * and a prefix, [skills] are the skills that the `/` list offers, and a tap on one calls [onSkill] (spec 22.6.3; plan 8F);
 * while "Run"'s skill [waiting] waits for an empty field, the screen says to clear it (spec 22.3.7).
 */
@Composable
internal fun ConversationScreen(
    ui: ScreenUi,
    field: String,
    onField: (String) -> Unit,
    @StringRes nextStep: Int?,
    reviewCount: Int,
    total: String?,
    choices: PickerChoices,
    actions: ConversationActions,
    reply: ReplyRequest?,
    onReplied: (ReplyRequest) -> Unit,
    skills: List<SkillChoice> = emptyList(),
    onSkill: (SkillChoice) -> Unit = {},
    waiting: String? = null,
    talk: TalkStatus = TalkStatus(),
    gone: List<GoneModel> = emptyList(),
    transcript: @Composable (modifier: Modifier, raiseKeyboard: () -> Unit) -> Unit,
) {
    val focus = rememberFieldFocus()
    // The field's text with its cursor and selection while the owner types; a text from elsewhere takes the cursor to its end.
    var typing by remember { mutableStateOf(TextFieldValue(field, TextRange(field.length))) }
    val shown = if (typing.text == field) typing else TextFieldValue(field, TextRange(field.length))
    LaunchedEffect(reply) {
        reply ?: return@LaunchedEffect
        focus.raiseKeyboard()
        onReplied(reply)
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            // The title keeps its width, and the button's label takes a second line when the font is large.
            Text(stringResource(R.string.conversation_title), Modifier.semantics { heading() }, softWrap = false, style = MaterialTheme.typography.titleLarge)
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                NewConversation(ui.stopAndNew, actions.newConversation)
            }
            MoreMenu(ui.model, total, choices, listens(talk), actions)
        }
        StatusLine(talk, actions.safety)
        if (nextStep != null) {
            Card(onClick = actions.setup, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                Text(stringResource(R.string.conversation_setup, stringResource(nextStep)), Modifier.padding(16.dp), style = MaterialTheme.typography.titleMedium)
            }
        }
        for (model in gone) GoneModelCard(model, actions)
        ChangesToReview(reviewCount, actions.review)
        transcript(Modifier.weight(1f).fillMaxWidth(), focus.raiseKeyboard)
        TaskBar(ui.goal, actions)
        SkillList(skills, onSkill)
        waiting?.let { name ->
            Text(stringResource(R.string.conversation_clear_to_start, "/$name"), Modifier.padding(top = 4.dp), style = ConversationLook.quiet)
        }
        Composer(
            meaning = ui.sends,
            field = { modifier ->
                TextField(
                    value = shown,
                    onValueChange = { value ->
                        typing = value
                        onField(value.text)
                    },
                    modifier = modifier.focusRequester(focus.requester).onFocusChanged(focus.changed).testTag(FIELD_TAG),
                    placeholder = { Text(stringResource(ui.sends.hint), style = ConversationLook.text) },
                    textStyle = ConversationLook.text,
                    // The composer's own surface holds the field and its buttons, so the field draws no box and no line.
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                        focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                    ),
                    // Up to four lines; Enter sends, as the field's one action.
                    maxLines = MAX_FIELD_LINES,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { if (field.isNotBlank()) actions.send() }),
                )
            },
            buttons = {
                TextButton(onClick = actions.speak) {
                    Glyph(Glyphs.MICROPHONE, Modifier.padding(end = 4.dp), size = 18.sp)
                    Text(stringResource(speakLabel(talk.speak)))
                }
                Button(onClick = actions.send, enabled = field.isNotBlank()) {
                    Glyph(Glyphs.SEND, Modifier.padding(end = 4.dp), size = 18.sp)
                    Text(stringResource(R.string.conversation_send))
                }
            },
        )
    }
}

/**
 * "New conversation". While a task is open it stops the task first ([stops]), so it asks: the owner stops a task with the one
 * Stop beside what the task does, and never by a tap up here. The question goes when the task ends by itself.
 */
@Composable
private fun NewConversation(stops: Boolean, onNew: () -> Unit) {
    var asking by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(stops) { if (!stops) asking = false }
    TextButton(onClick = { if (stops) asking = true else onNew() }) { Text(stringResource(R.string.conversation_new), textAlign = TextAlign.Center) }
    if (!asking || !stops) return
    AlertDialog(
        onDismissRequest = { asking = false },
        text = {
            GuardWindow()
            Text(stringResource(R.string.conversation_new_question))
        },
        confirmButton = {
            TextButton(
                onClick = {
                    asking = false
                    onNew()
                },
            ) { Text(stringResource(R.string.conversation_stop_and_new)) }
        },
        dismissButton = { TextButton(onClick = { asking = false }) { Text(stringResource(R.string.conversation_keep_task)) } },
    )
}

/**
 * The field, and below it what the next message does, right beside the buttons that send it; with large text the sentence
 * has a line of its own above the buttons.
 */
@Composable
private fun Composer(meaning: SendMeaning, field: @Composable (Modifier) -> Unit, buttons: @Composable () -> Unit) {
    Surface(Modifier.fillMaxWidth().padding(vertical = 8.dp), RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.padding(bottom = 6.dp)) {
            field(Modifier.fillMaxWidth())
            val large = LocalDensity.current.fontScale >= LARGE_TEXT
            val says: @Composable (Modifier) -> Unit = { modifier ->
                Text(stringResource(meaning.words), modifier, style = ConversationLook.small, color = ConversationLook.muted)
            }
            if (large) says(Modifier.padding(horizontal = 16.dp))
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp), Arrangement.spacedBy(4.dp, Alignment.End), Alignment.CenterVertically) {
                if (!large) says(Modifier.weight(1f))
                buttons()
            }
        }
    }
}

private const val LARGE_TEXT = 1.5f

private fun speakLabel(state: SpeakState): Int = when (state) {
    SpeakState.READY -> R.string.conversation_speak
    SpeakState.STARTING -> R.string.conversation_starting
    SpeakState.LISTENING -> R.string.conversation_listening
}

private fun listens(talk: TalkStatus): Boolean = talk.listening == ListeningLine.LISTENING || talk.listening == ListeningLine.STARTING

/**
 * "Listening for "Kestrel" · Safety: Standard · Test mode on" (spec 22.2), which the menu and the settings change. A tap
 * says what the mode asks and doesn't ask, with the way to the Safety page ([onSafety]).
 */
@Composable
private fun StatusLine(talk: TalkStatus, onSafety: () -> Unit) {
    var explaining by rememberSaveable { mutableStateOf(false) }
    val mode = talk.safety
    val listening = when (talk.listening) {
        ListeningLine.OFF -> R.string.conversation_status_off
        ListeningLine.STARTING -> R.string.conversation_status_starting
        ListeningLine.LISTENING -> R.string.conversation_status_listening
        ListeningLine.PAUSED -> R.string.conversation_status_paused
        ListeningLine.CALL -> R.string.conversation_status_call
    }
    Text(
        listOfNotNull(
            stringResource(listening, talk.name),
            mode?.let { safetyTitle(it) },
            stringResource(R.string.conversation_status_test_mode).takeIf { talk.testMode },
        ).joinToString(" · "),
        // The owner's own name for Kestrel is for his eyes, not for other accessibility tools or the agent.
        Modifier.fillMaxWidth()
            .clickable(enabled = mode != null, onClickLabel = stringResource(R.string.conversation_safety_explain), role = Role.Button) { explaining = true }
            .padding(bottom = 8.dp).semantics { if (talk.name != CalledNames.KESTREL) isSensitiveData = true },
        style = ConversationLook.small,
        color = ConversationLook.muted,
    )
    if (explaining && mode != null) {
        SafetyExplained(mode, talk.testMode, onDismiss = { explaining = false }) {
            explaining = false
            onSafety()
        }
    }
}

@Composable
private fun safetyTitle(mode: Mode): String = stringResource(R.string.conversation_status_safety, stringResource(ModeChoice.of(mode).title))

/** What [mode] asks and doesn't ask, in the Safety page's words, and what test mode adds. */
@Composable
private fun SafetyExplained(mode: Mode, testMode: Boolean, onDismiss: () -> Unit, onSafety: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(safetyTitle(mode)) },
        text = {
            GuardWindow()
            val words = listOfNotNull(
                ModeChoice.of(mode).detail,
                R.string.conversation_safety_unasked.takeIf { mode != Mode.FULL_AUTO },
                R.string.conversation_safety_test_mode.takeIf { testMode },
            )
            Text(words.map { stringResource(it) }.joinToString(" "), Modifier.verticalScroll(rememberScrollState()))
        },
        confirmButton = { TextButton(onClick = onSafety) { Text(stringResource(R.string.conversation_safety_open)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.providers_close)) } },
    )
}

/**
 * The conversation screen's field focus (design 10.3; plan 8B): the [requester] on the field, [raiseKeyboard], the one
 * function by which "Reply…" focuses the field and shows the keyboard, also on a field that kept its focus after Back
 * closed the keyboard, and [changed], which notes whether the owner left the field focused, so that a screen that Android
 * makes again, as after a rotation, keeps the field's focus and its keyboard.
 */
private class FieldFocus(val requester: FocusRequester, val raiseKeyboard: () -> Unit, val changed: (FocusState) -> Unit)

@Composable
private fun rememberFieldFocus(): FieldFocus {
    val requester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var focused by rememberSaveable { mutableStateOf(false) }
    // The saved value, read once, before the new field's first focus event.
    val focusedBefore = remember { focused }
    val focus = remember(requester, keyboard, lifecycle) {
        FieldFocus(
            requester,
            raiseKeyboard = {
                requester.requestFocus()
                keyboard?.show()
            },
            // Android takes the focus away as it takes the screen down, also for a rotation: only a change while the screen
            // is in front counts, and a field that gains focus always does.
            changed = { state -> if (state.isFocused || lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) focused = state.isFocused },
        )
    }
    LaunchedEffect(Unit) { if (focusedBefore) focus.raiseKeyboard() }
    return focus
}

/**
 * The top bar's menu (design 10.1 and 9.5 of sub-project 7; spec 22.3.7): "Past conversations", "Customizations" and
 * "Settings"; the conversation's model with what the conversation has cost, which opens the model picker; and the start or
 * the pause of listening.
 */
@Composable
private fun MoreMenu(model: ModelChoice, total: String?, choices: PickerChoices, listens: Boolean, actions: ConversationActions) {
    var open by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    val item: @Composable (Int, () -> Unit) -> Unit = { label, onClick ->
        DropdownMenuItem(
            text = { Text(stringResource(label)) },
            onClick = {
                open = false
                onClick()
            },
        )
    }
    Box {
        TextButton(onClick = { open = true }) { Text(stringResource(R.string.conversation_more)) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            // The menu is a window of its own (design 12.2).
            GuardWindow()
            item(R.string.past_title, actions.past)
            item(R.string.customizations_title, actions.customizations)
            item(R.string.conversation_settings, actions.settings)
            HorizontalDivider()
            item(if (listens) R.string.conversation_pause_listening else R.string.conversation_start_listening, actions.toggleListening)
            DropdownMenuItem(
                text = {
                    Column {
                        Text(stringResource(R.string.model_picker, modelName(model, choices)))
                        total?.let { Text(it, style = ConversationLook.small, color = ConversationLook.muted) }
                    }
                },
                onClick = {
                    open = false
                    actions.openPicker()
                    picking = true
                },
                modifier = Modifier.testTag(MODEL_PICKER_TAG),
            )
        }
    }
    if (picking) ModelPicker(model, choices, onDismiss = { picking = false }, actions.chooseModel)
}

/**
 * The open task in one line above the field, always in reach: what it does now, with Stop, or why it is paused, with Stop and
 * Continue, as on the goal notification (design 6.4, 6.5 and 10.1). Nothing while no task is open, or while a card carries
 * the task's buttons.
 */
@Composable
private fun TaskBar(goal: GoalControls, actions: ConversationActions) {
    val words = when (goal) {
        GoalControls.None -> return
        is GoalControls.Working -> goal.now
        is GoalControls.Held -> goal.why
    }
    val paused = goal is GoalControls.Held
    val stop: @Composable () -> Unit = {
        OutlinedButton(onClick = actions.stop) {
            Glyph(Glyphs.STOP, Modifier.padding(end = 4.dp), size = 18.sp)
            Text(stringResource(R.string.conversation_stop))
        }
    }
    val says: @Composable (Modifier) -> Unit = { Text(words, it, style = ConversationLook.quiet) }
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        if (!paused && LocalDensity.current.fontScale < LARGE_TEXT) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                says(Modifier.weight(1f))
                stop()
            }
        } else {
            says(Modifier.fillMaxWidth())
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp, Alignment.End)) {
                stop()
                if (paused) Button(onClick = actions.continueGoal) { Text(stringResource(R.string.conversation_continue)) }
            }
        }
    }
}

/**
 * The open question or hand-over (design 10.3), on the conversation and on the past conversations' pages. Its buttons
 * ignore taps for the card's first [CARD_ARMING_MILLIS], as the overlay's do, so that a tap aimed at the card before it
 * never answers it, and each tap names its question (Task A2). With the field right below it ([fieldBelow]), the card has only
 * the answers that are a tap, because the owner types and speaks his own there; "Edit…" and, elsewhere, "Type an answer" call
 * [onReply], which puts the keyboard on the field (the screen's `raiseKeyboard`). A card that only the overlay answers shows its words and "Show the app", which
 * takes the screen to the back (design 12.2), and says where the answer is given ([note]).
 */
@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun CardRow(card: OwnerCard, onReply: () -> Unit, actions: ConversationActions, note: CardNote = CardNote(), fieldBelow: Boolean = true) {
    // Keyed by the card's question number and the screen's visit, so that a new question's card starts unarmed, and so does
    // the card that the owner finds when he comes back to the screen.
    val visit = LocalScreenVisit.current
    var armed by remember(card.key, visit) { mutableStateOf(false) }
    LaunchedEffect(card.key, visit) {
        delay(CARD_ARMING_MILLIS)
        armed = true
    }
    val colors = MaterialTheme.colorScheme
    Card(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(colors.primaryContainer, colors.onPrimaryContainer),
        border = BorderStroke(1.dp, colors.primary),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(card.text, Modifier.semantics { heading() }, style = ConversationLook.text)
            note.why?.let { Text(it, style = ConversationLook.quiet) }
            if (!card.answersOnScreen) {
                val app = note.app ?: stringResource(R.string.conversation_card_other_app)
                val where = when (card.kind) {
                    null -> R.string.conversation_card_step
                    QuestionKind.CONFIRM -> R.string.conversation_card_in_app
                    else -> R.string.conversation_card_pick
                }
                Text(stringResource(where, app), style = ConversationLook.quiet)
                Button(onClick = { if (armed) actions.showApp() }) { Text(stringResource(R.string.conversation_show_app, app)) }
                return@Column
            }
            val choose: (CardButton) -> Unit = { choice ->
                if (armed) {
                    if (choice.opensField) onReply()
                    actions.choose(card, choice)
                }
            }
            // The answers stand out; the other ways to give one, which answer nothing yet, stand below them as plain words.
            val (answers, others) = card.choices.partition { it.answer != null }
            val ways = if (fieldBelow) others - setOf(CardChoice.Reply, CardChoice.Speak) else others
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (choice in answers) {
                    val leads = choice.answer == ChannelAnswer.Yes
                    if (leads) Button(onClick = { choose(choice) }) { Text(labelOf(card, choice)) } else OutlinedButton(onClick = { choose(choice) }) { Text(labelOf(card, choice)) }
                }
            }
            if (ways.isNotEmpty()) FlowRow { for (choice in ways) TextButton(onClick = { choose(choice) }) { Text(labelOf(card, choice)) } }
        }
    }
}

// A pick's button says its choice; every other button says its kind's word, as on the overlay's card.
@Composable
private fun labelOf(card: OwnerCard, choice: CardButton): String = when (choice) {
    is CardChoice.Pick -> card.picks[choice.number - 1]
    // On this screen, these two say what their tap does here.
    CardChoice.Reply -> stringResource(R.string.conversation_card_type)
    CardChoice.Speak -> stringResource(R.string.conversation_card_speak)
    is CardWord -> stringResource(choice.label)
}

/**
 * The field's `/` list (spec 22.6.3 and 22.7.1; plan 8F): [skills], each with its name after its `/` and its
 * description, at most [SKILL_LIST_HEIGHT] high; a tap calls [onSkill]. Nothing while the list offers none.
 */
@Composable
private fun SkillList(skills: List<SkillChoice>, onSkill: (SkillChoice) -> Unit) {
    if (skills.isEmpty()) return
    val label = stringResource(R.string.conversation_skills)
    Card(Modifier.fillMaxWidth().padding(top = 4.dp).semantics { contentDescription = label }) {
        Column(Modifier.heightIn(max = SKILL_LIST_HEIGHT).verticalScroll(rememberScrollState())) {
            for (skill in skills) {
                ListItem(
                    headlineContent = { Text("/${skill.name}") },
                    supportingContent = { Text(skill.description, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    modifier = Modifier.clickable { onSkill(skill) },
                )
            }
        }
    }
}

private val SKILL_LIST_HEIGHT = 200.dp

private const val MAX_FIELD_LINES = 4

/** A chosen model that its provider no longer has (spec 10.6): one tap takes the suggested one, and nothing changes without it. */
@Composable
private fun GoneModelCard(gone: GoneModel, actions: ConversationActions) {
    Card(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Column(Modifier.padding(16.dp)) {
            Text(stringResource(R.string.conversation_model_gone, roleTitle(gone.role), gone.provider, gone.name), style = ConversationLook.text)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                gone.replacement?.let { UseInstead(Replacement(it.name) { actions.useInstead(gone) }) }
                TextButton(onClick = actions.profiles) { Text(stringResource(R.string.conversation_model_choose)) }
            }
        }
    }
}

/** "2 changes to review" (spec 22.4.3), while candidates wait; a tap opens the Customizations screen's Review tab. */
@Composable
internal fun ChangesToReview(count: Int, onOpen: () -> Unit) {
    if (count <= 0) return
    TextButton(onClick = onOpen, modifier = Modifier.padding(horizontal = 8.dp)) {
        Text(pluralStringResource(R.plurals.conversation_changes_to_review, count, count))
    }
}
