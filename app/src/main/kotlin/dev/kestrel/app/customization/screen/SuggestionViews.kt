package dev.kestrel.app.customization.screen

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.kestrel.agent.guidance.MemoryTexts
import dev.kestrel.agent.guidance.SuggestionRef
import dev.kestrel.conversation.ConversationTexts

/** How "Draft it" on a skill offer of the transcript's card went (spec 22.8.1; plan 8H, Task 9). */
internal enum class OfferDraft {
    /** The draft's model call runs. */
    DRAFTING,

    /** The draft is staged, and waits on the Review tab for the owner's approval. */
    WAITS,

    /** The draft failed, and the offer still waits. */
    FAILED,
}

/**
 * The suggestions that wait for the owner (spec 22.8.1; plans 8E and 8H), on the Review tab and on the transcript's card
 * alike, each by its kind's question ([MemoryTexts.suggestion]): memory entries and route lines with Accept, Edit and
 * Reject, and a skill offer with "Draft it" and Reject, but no Edit, because it holds no text before its draft; on the
 * card, an offer's draft that runs or failed says so ([drafts]). A route's labels came from a screen, which the line says;
 * a memory entry is the owner's own words.
 */
@Composable
internal fun SuggestionList(
    suggestions: List<SuggestionRef>,
    onAccept: (String) -> Unit,
    onEdit: (String) -> Unit,
    onReject: (String) -> Unit,
    onDraft: (String) -> Unit,
    drafts: Map<String, OfferDraft> = emptyMap(),
) {
    Column {
        Text(CustomizationTexts.SUGGESTIONS, style = MaterialTheme.typography.titleSmall)
        for (suggestion in suggestions) {
            Card(Modifier.padding(vertical = 4.dp)) {
                Column(Modifier.padding(12.dp)) {
                    Text(MemoryTexts.suggestion(suggestion), style = MaterialTheme.typography.bodyMedium)
                    if (suggestion is SuggestionRef.Route) Text(CustomizationTexts.FROM_SCREEN, style = MaterialTheme.typography.labelSmall)
                    when (drafts[suggestion.id]) {
                        OfferDraft.DRAFTING -> Text(CustomizationTexts.DRAFTING, style = MaterialTheme.typography.bodySmall)
                        OfferDraft.FAILED -> Text(ConversationTexts.SKILL_NOT_DRAFTED, style = MaterialTheme.typography.bodySmall)
                        OfferDraft.WAITS, null -> Unit
                    }
                    if (drafts[suggestion.id] != OfferDraft.DRAFTING) Answers(suggestion, onAccept, onEdit, onReject, onDraft)
                }
            }
        }
    }
}

/** The transcript card's [count] drafted skills (plan 8H, Task 9): each waits on the Review tab, which a tap opens ([onOpen]). */
@Composable
internal fun DraftsWaiting(count: Int, onOpen: () -> Unit) {
    repeat(count) { TextButton(onClick = onOpen) { Text(CustomizationTexts.DRAFT_WAITS) } }
}

@Composable
private fun Answers(suggestion: SuggestionRef, onAccept: (String) -> Unit, onEdit: (String) -> Unit, onReject: (String) -> Unit, onDraft: (String) -> Unit) {
    Row {
        if (suggestion is SuggestionRef.SkillOffer) {
            TextButton(onClick = { onDraft(suggestion.id) }) { Text(CustomizationTexts.DRAFT_IT) }
        } else {
            TextButton(onClick = { onAccept(suggestion.id) }) { Text(CustomizationTexts.ACCEPT) }
            TextButton(onClick = { onEdit(suggestion.id) }) { Text(CustomizationTexts.EDIT) }
        }
        TextButton(onClick = { onReject(suggestion.id) }) { Text(CustomizationTexts.REJECT) }
    }
}
