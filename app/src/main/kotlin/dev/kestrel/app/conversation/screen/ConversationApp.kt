package dev.kestrel.app.conversation.screen

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import dev.kestrel.agent.guidance.GuidanceReference
import dev.kestrel.agent.guidance.SuggestionAnswer
import dev.kestrel.app.customization.screen.CustomizationsActivity
import dev.kestrel.conversation.goal.SkillStart
import dev.kestrel.conversation.model.InputIntent
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/**
 * The conversation screen's host (design 10.1 of sub-project 7; plan 8B): it draws [ConversationScreen] from [screen]'s
 * model, the conversation's view, the open card and the shown conversation's transcript, and the field's words, and holds only
 * "Run"'s `/name ` while it waits for an empty field (spec 22.3.7; plan 8F). It gives the field's `/` list the skills
 * that the owner may start (spec 22.6.3), and what it draws the screen's visit ([LocalScreenVisit]). "Reply…" on the cards
 * in the transcript puts the
 * keyboard on the field through the screen's own function; "Reply…" on the overlay's card and on the past conversations'
 * pages is a request ([ConversationScreenViewModel.replyRequest]), which closes the pages and which the screen then acts
 * on once, while its question is open; a request whose question is no longer open is dropped.
 */
@Composable
internal fun ConversationApp(
    screen: ConversationScreenViewModel,
    @StringRes nextStep: Int?,
    onSettings: () -> Unit,
    onSetup: () -> Unit,
    onCustomizations: () -> Unit,
    reviewCount: Int,
    openReview: () -> Unit,
    onReference: (GuidanceReference) -> Unit,
    onShowApp: () -> Unit,
) {
    val state by screen.model.state.collectAsState()
    val view by screen.view.collectAsState()
    val card by screen.card.collectAsState()
    val pages by screen.pastPages.collectAsState()
    val visit by screen.visits.collectAsState()
    val open by screen.transcript.collectAsState()
    val pastPage by screen.pastPage.collectAsState()
    val choices by screen.pickerChoices.collectAsState()
    val reply by screen.replyRequest.collectAsState()
    val skills by screen.skillChoices.collectAsState()
    val talk by screen.talk.collectAsState()
    val field = screen.field
    // "Run"'s `/name ` (spec 22.3.7; plan 8F, change to the design 6), taken once on each of the screen's visits in front:
    // it waits here until the field is empty, so that a field that holds the owner's text keeps it.
    var waiting by rememberSaveable { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val host = remember(context, screen) {
        TranscriptHost(
            copy = { text -> SensitiveClip.copy(context, text) },
            openLink = { address -> openInBrowser(context, address) },
            screenshot = { run, call -> screen.screenshot(run, call)?.bytes },
            openReference = onReference,
            suggestions = TranscriptSuggestions(
                waiting = screen.suggestions.waiting,
                drafts = screen.suggestions.drafts,
                read = screen.suggestions::read,
                accept = { id -> screen.suggestions.answer(id, SuggestionAnswer.ACCEPT) },
                // Spec 22.8.1: "Edit" takes the suggestion into Kestrel's editor on the Customizations screen.
                edit = { id -> context.startActivity(CustomizationsActivity.editSuggestion(context, id)) },
                reject = { id -> screen.suggestions.answer(id, SuggestionAnswer.REJECT) },
                // Plan 8H, Task 9: "Draft it" drafts the skill here; the card then says that the draft waits on the Review
                // tab, which a tap opens.
                draft = screen.suggestions::draft,
                openReview = openReview,
            ),
        )
    }

    LaunchedEffect(visit) { screen.takeOffer()?.let { waiting = it } }
    LaunchedEffect(waiting, field.text.isBlank()) {
        val offered = waiting ?: return@LaunchedEffect
        if (field.text.isBlank()) {
            field.text = offered
            waiting = null
        }
    }
    // The `/` list reads the skills that the owner may start each time it opens (spec 22.6.3).
    val listing = SkillChoices.prefix(field.text) != null
    LaunchedEffect(listing) { if (listing) screen.loadSkills() }
    // A "Reply…" request brings the conversation back from the past conversations, where the screen acts on it.
    val replying = reply?.takeIf { card?.question == it.question }
    LaunchedEffect(reply, replying) {
        val request = reply ?: return@LaunchedEffect
        if (replying == null) screen.replied(request) else screen.closePast()
    }

    val actions = ConversationActions(
        send = screen::send,
        speak = screen::listen,
        stop = { screen.input(InputIntent.Stop) },
        continueGoal = { screen.input(InputIntent.Continue) },
        cancel = { screen.input(InputIntent.Stop) },
        newConversation = screen::newConversation,
        settings = onSettings,
        past = screen::openPast,
        customizations = onCustomizations,
        review = openReview,
        setup = onSetup,
        showApp = onShowApp,
        choose = screen::choose,
        chooseModel = screen::chooseModel,
        openPicker = screen::loadPicker,
        toggleListening = screen::toggleListening,
    )
    // The card's buttons arm again on each of the screen's visits in front (review of Task 7), on the conversation and on
    // the past conversations' pages alike.
    CompositionLocalProvider(LocalScreenVisit provides visit) {
        val shown = pages
        if (shown != null) {
            val past = PastActions(
                query = { text -> screen.past { it.copy(query = text) } },
                open = { id -> screen.past { PastPagesRules.opened(it, id) } },
                back = { screen.past(PastPagesRules::back) },
                askDelete = { id -> screen.past { PastPagesRules.askedDelete(it, id) } },
                dismissDelete = { screen.past { it.copy(deleting = null) } },
                confirmDelete = screen::confirmDelete,
                continueConversation = screen::continuePast,
            )
            // "Reply…" on the card asks the conversation's screen for its field and its keyboard.
            PastPages(shown, screen.pastConversations, pastPage, host, screen.zone, screen.nowWall, past) {
                card?.let { asking -> CardRow(asking, onReply = { asking.question?.let(screen::reply) }, actions = actions, note = ConversationScreenRules.ui(state, view, asking).cardNote, fieldBelow = false) }
            }
        } else {
            val ui = ConversationScreenRules.ui(state, view, card)
            // The transcript of the conversation that the screen shows, and nothing of another, for the list and the total.
            val shownTranscript = open?.takeIf { it.id == ui.shown }
            val runs by remember(shownTranscript) { shownTranscript?.pager?.window?.map { it.runs } ?: flowOf(emptyList()) }.collectAsState(emptyList())
            val total = remember(runs) { TranscriptItems.total(runs) }
            ConversationScreen(
                ui, field.text, { field.text = it }, nextStep, reviewCount, total, choices, actions, replying, screen::replied,
                skills = SkillChoices.matching(skills, field.text),
                onSkill = { skill -> field.text = SkillStart.typed(skill.name) },
                waiting = waiting?.let { SkillStart.parse(it)?.name },
                talk = talk,
            ) { modifier, raiseKeyboard ->
                TranscriptPane(
                    open = shownTranscript,
                    records = ui.records,
                    continuedAtWall = ui.continuedAtWall,
                    endedAtWall = ui.endedAtWall,
                    card = ui.card,
                    live = ui.shown != null && ui.shown == view.id,
                    zone = screen.zone,
                    nowWall = screen.nowWall,
                    host = host,
                    cardRow = { asking -> CardRow(asking, onReply = raiseKeyboard, actions = actions, note = ui.cardNote) },
                    modifier = modifier,
                    task = ui.task,
                )
            }
        }
    }
}

// Spec 22.2.5: the owner confirmed this web address (only http and https reach here, MarkdownBlocks.isWeb), and only a
// browser opens it, as the question said: the selector picks among the browsers, so a verified App Link of another app
// does not take it. Without a browser, the tap does nothing.
private fun openInBrowser(context: Context, address: String) {
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(address))
        .addCategory(Intent.CATEGORY_BROWSABLE)
        .apply { selector = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_BROWSER) }
    try {
        context.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
    }
}
