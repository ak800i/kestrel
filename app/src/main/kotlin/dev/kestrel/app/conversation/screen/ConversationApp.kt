package dev.kestrel.app.conversation.screen

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import dev.kestrel.conversation.model.InputIntent
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/**
 * The conversation screen's host (design 10.1 of sub-project 7; plan 8B): it draws [ConversationScreen] from [screen]'s
 * model, the conversation's view, the open card and the shown conversation's transcript, and holds only the field's words;
 * it gives what it draws the screen's visit ([LocalScreenVisit]). [replyTo] is the question that "Reply…" opened the
 * screen for: the keyboard goes up on the field while that question is open.
 */
@Composable
internal fun ConversationApp(
    screen: ConversationScreenViewModel,
    setupNeeded: Boolean,
    replyTo: Int?,
    onSettings: () -> Unit,
    onSetup: () -> Unit,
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
    var field by rememberSaveable { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    val context = LocalContext.current
    val host = remember(context, screen) {
        TranscriptHost(
            copy = { text -> SensitiveClip.copy(context, text) },
            openLink = { address -> openInBrowser(context, address) },
            screenshot = { run, call -> screen.screenshot(run, call)?.bytes },
        )
    }

    LaunchedEffect(field.isNotBlank()) { screen.field(field.isNotBlank()) }
    // "Reply…" brings the conversation back from the past conversations, and then puts the keyboard on its field.
    LaunchedEffect(replyTo, card) {
        if (replyTo != null && card?.question == replyTo) screen.closePast()
    }
    var replyField by remember { mutableStateOf(false) }
    LaunchedEffect(replyTo, card, pages, replyField) {
        if (pages == null && (replyField || (replyTo != null && card?.question == replyTo))) {
            focus.requestFocus()
            replyField = false
        }
    }

    val actions = ConversationActions(
        send = { if (screen.send(field)) field = "" },
        speak = screen::listen,
        stop = { screen.input(InputIntent.Stop) },
        continueGoal = { screen.input(InputIntent.Continue) },
        cancel = { screen.input(InputIntent.Stop) },
        newConversation = screen::newConversation,
        settings = onSettings,
        past = screen::openPast,
        setup = onSetup,
        showApp = onShowApp,
        choose = screen::choose,
        chooseModel = screen::chooseModel,
        openPicker = screen::loadPicker,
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
            // "Reply…" on the card closes the pages and then puts the keyboard on the conversation's field.
            PastPages(shown, screen.pastConversations, pastPage, host, screen.zone, screen.nowWall, past) {
                card?.let { asking ->
                    CardRow(asking, onReply = {
                        screen.closePast()
                        replyField = true
                    }, actions = actions)
                }
            }
        } else {
            val ui = ConversationScreenRules.ui(state, view, card)
            // The transcript of the conversation that the screen shows, and nothing of another, for the list and the total.
            val shownTranscript = open?.takeIf { it.id == ui.shown }
            val runs by remember(shownTranscript) { shownTranscript?.pager?.window?.map { it.runs } ?: flowOf(emptyList()) }.collectAsState(emptyList())
            val total = remember(runs) { TranscriptItems.total(runs) }
            ConversationScreen(ui, field, { field = it }, setupNeeded, total, choices, focus, actions) { modifier ->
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
                    cardRow = { asking -> CardRow(asking, onReply = { focus.requestFocus() }, actions = actions) },
                    modifier = modifier,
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
