package dev.kestrel.app.conversation.screen

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.kestrel.agent.port.ModelChoice
import dev.kestrel.app.R
import dev.kestrel.app.conversation.CardButton
import dev.kestrel.app.conversation.CardChoice
import dev.kestrel.app.conversation.CardWord
import dev.kestrel.app.conversation.OwnerCard
import dev.kestrel.app.goal.GoalTexts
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
)

/**
 * The conversation screen (design 10.1 of sub-project 7; spec 22.2), drawn from [ui]: the top bar with "New conversation"
 * (or "Stop and start new") and the menu; whether Kestrel listens, which a tap changes as the Quick Settings tile does, with
 * the safety mode and test mode ([talk]); the model picker with the conversation's choice and its [total]; the banner with
 * the setup checklist's next step ([nextStep], its title's string) while it is not done; "N changes to review" while [reviewCount] candidates wait (plan 8D); the
 * [transcript], whose last item is the open question's or hand-over's
 * card; the goal's Stop or its hold's way to go on with Continue and Cancel; and the field with Send and Speak. Every
 * button is a Material button with its own label, so that Voice Access and TalkBack can name it.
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
                TextButton(onClick = actions.newConversation) {
                    Text(
                        stringResource(if (ui.stopAndNew) R.string.conversation_stop_and_new else R.string.conversation_new),
                        textAlign = TextAlign.Center,
                    )
                }
            }
            MoreMenu(actions)
        }
        StatusLine(talk, actions.toggleListening)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            ModelPicker(ui.model, choices, actions.openPicker, actions.chooseModel)
            total?.let { Text(it, Modifier.weight(1f), style = MaterialTheme.typography.labelMedium) }
        }
        if (nextStep != null) {
            Card(onClick = actions.setup, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                Text(stringResource(R.string.conversation_setup, stringResource(nextStep)), Modifier.padding(16.dp), style = MaterialTheme.typography.titleMedium)
            }
        }
        ChangesToReview(reviewCount, actions.review)
        transcript(Modifier.weight(1f).fillMaxWidth(), focus.raiseKeyboard)
        GoalRow(ui.goal, actions)
        SkillList(skills, onSkill)
        waiting?.let { name ->
            Text(stringResource(R.string.conversation_clear_to_start, "/$name"), Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodyMedium)
        }
        FieldAndButtons(
            field = { modifier ->
                OutlinedTextField(
                    value = shown,
                    onValueChange = { value ->
                        typing = value
                        onField(value.text)
                    },
                    modifier = modifier.focusRequester(focus.requester).onFocusChanged(focus.changed).testTag(FIELD_TAG),
                    placeholder = { Text(stringResource(R.string.conversation_hint)) },
                    // Up to four lines; Enter sends, as the field's one action.
                    maxLines = MAX_FIELD_LINES,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { if (field.isNotBlank()) actions.send() }),
                )
            },
            buttons = {
                Button(onClick = actions.send, enabled = field.isNotBlank()) { Text(stringResource(R.string.conversation_send)) }
                OutlinedButton(onClick = actions.speak) { Text(stringResource(speakLabel(talk.speak))) }
            },
        )
    }
}

// The field with its buttons beside it, or, with large text, below it, so that the field keeps the screen's width.
@Composable
private fun FieldAndButtons(field: @Composable (Modifier) -> Unit, buttons: @Composable () -> Unit) {
    val padded = Modifier.fillMaxWidth().padding(vertical = 8.dp)
    val spaced = Arrangement.spacedBy(8.dp)
    if (LocalDensity.current.fontScale >= LARGE_TEXT) {
        Column(padded, verticalArrangement = spaced) {
            field(Modifier.fillMaxWidth())
            Row(horizontalArrangement = spaced) { buttons() }
        }
    } else {
        Row(padded, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = spaced) {
            field(Modifier.weight(1f))
            buttons()
        }
    }
}

private const val LARGE_TEXT = 1.5f

private fun speakLabel(state: SpeakState): Int = when (state) {
    SpeakState.READY -> R.string.conversation_speak
    SpeakState.STARTING -> R.string.conversation_starting
    SpeakState.LISTENING -> R.string.conversation_listening
}

/** "Listening · Safety: Standard · Test mode on" (spec 22.2); a tap starts, pauses or resumes listening, as the tile does. */
@Composable
private fun StatusLine(talk: TalkStatus, onToggle: () -> Unit) {
    val listening = when (talk.listening) {
        ListeningLine.OFF -> R.string.conversation_status_off
        ListeningLine.STARTING -> R.string.conversation_status_starting
        ListeningLine.LISTENING -> R.string.conversation_status_listening
        ListeningLine.PAUSED -> R.string.conversation_status_paused
        ListeningLine.CALL -> R.string.conversation_status_call
    }
    val safety = when (talk.safety) {
        null -> null
        Mode.STANDARD -> R.string.safety_mode_standard
        Mode.RELAXED -> R.string.safety_mode_relaxed
        Mode.FULL_AUTO -> R.string.safety_mode_full_auto
    }
    val listens = talk.listening == ListeningLine.LISTENING || talk.listening == ListeningLine.STARTING
    val action = stringResource(if (listens) R.string.conversation_pause_listening else R.string.conversation_start_listening)
    Text(
        listOfNotNull(
            stringResource(listening),
            safety?.let { stringResource(R.string.conversation_status_safety, stringResource(it)) },
            stringResource(R.string.conversation_status_test_mode).takeIf { talk.testMode },
        ).joinToString(" · "),
        Modifier.fillMaxWidth().clickable(onClickLabel = action, role = Role.Button, onClick = onToggle).padding(vertical = 12.dp),
        style = MaterialTheme.typography.bodyMedium,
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

/** The top bar's menu (design 10.1 and 9.5 of sub-project 7; spec 22.3.7): "Past conversations", "Customizations" and "Settings". */
@Composable
private fun MoreMenu(actions: ConversationActions) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }) { Text(stringResource(R.string.conversation_more)) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            // The menu is a window of its own (design 12.2).
            GuardWindow()
            DropdownMenuItem(
                text = { Text(stringResource(R.string.past_title)) },
                onClick = {
                    open = false
                    actions.past()
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.customizations_title)) },
                onClick = {
                    open = false
                    actions.customizations()
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.conversation_settings)) },
                onClick = {
                    open = false
                    actions.settings()
                },
            )
        }
    }
}

/**
 * Stop while the goal works, with plan 7E's words while its round waits behind the owner's instant command, whose own text
 * the bar shows then; while it is held, how to go on, with Continue and Cancel (design 6.4, 6.5 and 10.1).
 */
@Composable
private fun GoalRow(goal: GoalControls, actions: ConversationActions) {
    when (goal) {
        GoalControls.None -> Unit
        is GoalControls.Working -> Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
            if (goal.behindCommand) Text(GoalTexts.BEHIND_COMMAND, style = MaterialTheme.typography.bodyMedium)
            Button(onClick = actions.stop, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.conversation_stop)) }
        }
        is GoalControls.Held -> Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
            Text(goal.how, style = MaterialTheme.typography.bodyMedium)
            // Cancel, then Continue, as on the goal notification (plan 7E).
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = actions.cancel) { Text(stringResource(R.string.conversation_cancel)) }
                Button(onClick = actions.continueGoal) { Text(stringResource(R.string.conversation_continue)) }
            }
        }
    }
}

/**
 * The open question or hand-over (design 10.3), on the conversation and on the past conversations' pages. Its buttons
 * ignore taps for the card's first [CARD_ARMING_MILLIS], as the overlay's do, so that a tap aimed at the card before it
 * never answers it, and each tap names its question (Task A2); "Reply…" calls [onReply], which puts the keyboard on the
 * field (the screen's `raiseKeyboard`). A card that only the overlay answers shows its words and "Show the app", which
 * takes the screen to the back (design 12.2).
 */
@Composable
internal fun CardRow(card: OwnerCard, onReply: () -> Unit, actions: ConversationActions) {
    // Keyed by the card's question number and the screen's visit, so that a new question's card starts unarmed, and so does
    // the card that the owner finds when he comes back to the screen.
    val visit = LocalScreenVisit.current
    var armed by remember(card.key, visit) { mutableStateOf(false) }
    LaunchedEffect(card.key, visit) {
        delay(CARD_ARMING_MILLIS)
        armed = true
    }
    Card(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Column(Modifier.padding(16.dp)) {
            Text(card.text, style = MaterialTheme.typography.bodyLarge)
            if (!card.answersOnScreen) {
                TextButton(onClick = { if (armed) actions.showApp() }) { Text(stringResource(R.string.conversation_show_app)) }
                return@Column
            }
            for (row in card.choices.chunked(ROW_BUTTONS)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (choice in row) {
                        TextButton(onClick = {
                            if (armed) {
                                if (choice.opensField) onReply()
                                actions.choose(card, choice)
                            }
                        }) { Text(labelOf(card, choice)) }
                    }
                }
            }
        }
    }
}

// A pick's button says its choice; every other button says its kind's word, as on the overlay's card.
@Composable
private fun labelOf(card: OwnerCard, choice: CardButton): String = when (choice) {
    is CardChoice.Pick -> card.picks[choice.number - 1]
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

private const val ROW_BUTTONS = 3

private const val MAX_FIELD_LINES = 4

/** "2 changes to review" (spec 22.4.3), while candidates wait; a tap opens the Customizations screen's Review tab. */
@Composable
internal fun ChangesToReview(count: Int, onOpen: () -> Unit) {
    if (count <= 0) return
    TextButton(onClick = onOpen, modifier = Modifier.padding(horizontal = 8.dp)) {
        Text(pluralStringResource(R.plurals.conversation_changes_to_review, count, count))
    }
}
