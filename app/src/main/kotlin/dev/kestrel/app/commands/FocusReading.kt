package dev.kestrel.app.commands

import dev.kestrel.app.orchestrator.InputFocus
import dev.kestrel.safety.SensitiveInput
import dev.kestrel.safety.SensitiveKind
import dev.kestrel.screen.model.ScreenElement
import dev.kestrel.screen.model.ScreenSnapshot
import dev.kestrel.screen.model.ScreenTree

/**
 * What has the focus in a snapshot (design spec, sections 9.7, 13.5 and 22.7.2), as a function of a snapshot and
 * [EditingState], so that JVM tests check it on made-up snapshots. `privateInput`, Kestrel's one check of private input:
 * the focused text field holds a password, by its node, by [EditingState]'s memory of a field that showed its password,
 * or because the input that its app started last has a password's type ([typingPassword], for the field's package); or
 * the focused text field, or else another focused element, is private input by [SensitiveInput]'s one definition. Reading
 * the password moves [EditingState]'s memory of the last password field to the field that has the focus now, as the text
 * commands' own password check does; dictation is read without changing anything.
 */
internal object FocusReading {
    fun of(snapshot: ScreenSnapshot, editing: EditingState, typingPassword: (String?) -> Boolean): InputFocus {
        val field = TextFields.focused(snapshot)
        return InputFocus(
            privateInput = privateInput(snapshot, field, editing, typingPassword),
            dictating = editing.dictatingField(snapshot) != null,
            typing = field != null && TextFields.keyboardShows(snapshot),
            front = ScreenTree.frontWindow(snapshot)?.packageName,
        )
    }

    // The text field first, because the field that TextFields finds may be held by a focused element that is no field.
    private fun privateInput(snapshot: ScreenSnapshot, field: ScreenElement?, editing: EditingState, typingPassword: (String?) -> Boolean): SensitiveKind? {
        if (field != null && editing.hides(field, typingPassword(field.packageName))) return SensitiveKind.PASSWORD
        field?.let(SensitiveInput::of)?.let { return it }
        return snapshot.elements.asSequence().filter { it.focused }.firstNotNullOfOrNull(SensitiveInput::of)
    }
}
