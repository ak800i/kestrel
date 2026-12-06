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

/**
 * The suggestions that wait for the owner (spec 22.8.1; plans 8E and 8H), on the Review tab and on the transcript's card
 * alike: memory entries and route lines with Accept, Edit and Reject, and a skill offer with "Draft it" and Reject, but no
 * Edit, because it holds no text before its draft. A route's labels came from a screen, which the line says; a memory
 * entry is the owner's own words.
 */
@Composable
internal fun SuggestionList(
    suggestions: List<SuggestionRef>,
    onAccept: (String) -> Unit,
    onEdit: (String) -> Unit,
    onReject: (String) -> Unit,
    onDraft: (String) -> Unit,
) {
    Column {
        Text(CustomizationTexts.SUGGESTIONS, style = MaterialTheme.typography.titleSmall)
        for (suggestion in suggestions) {
            Card(Modifier.padding(vertical = 4.dp)) {
                Column(Modifier.padding(12.dp)) {
                    Text(MemoryTexts.suggestion(suggestion), style = MaterialTheme.typography.bodyMedium)
                    if (suggestion is SuggestionRef.Route) Text(CustomizationTexts.FROM_SCREEN, style = MaterialTheme.typography.labelSmall)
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
            }
        }
    }
}
