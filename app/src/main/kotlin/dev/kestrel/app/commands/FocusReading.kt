package dev.kestrel.app.commands

import dev.kestrel.app.orchestrator.InputFocus
import dev.kestrel.safety.SensitiveInput
import dev.kestrel.safety.SensitiveKind
import dev.kestrel.screen.model.ScreenElement
import dev.kestrel.screen.model.ScreenSnapshot
import dev.kestrel.screen.model.ScreenTree

/**
 * What has the focus in a snapshot (design spec, sections 9.7, 13.5 and 22.7.2), as a pure function, so that JVM tests
 * check it on made-up snapshots. `privateInput`, Kestrel's one check of private input: the focused text field holds a
 * password, by its node, by [EditingState]'s memory of a field that showed its password, or because the input that its
 * app started last has a password's type ([typingPassword], for the field's package); or it is a field of the credentials
 * category by its names; or the focused element marks itself as data-sensitive ([SensitiveInput]). Dictation is read
 * without changing [editing]'s state.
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

    private fun privateInput(snapshot: ScreenSnapshot, field: ScreenElement?, editing: EditingState, typingPassword: (String?) -> Boolean): SensitiveKind? {
        if (field != null && editing.hides(field, typingPassword(field.packageName))) return SensitiveKind.PASSWORD
        field?.let(SensitiveInput::of)?.let { return it }
        return snapshot.elements.firstOrNull { it.focused && it.dataSensitive }?.let { SensitiveKind.DATA_SENSITIVE }
    }
}
