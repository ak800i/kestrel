package dev.kestrel.agent.loop

import dev.kestrel.agent.port.Expect
import dev.kestrel.agent.port.Press
import dev.kestrel.agent.port.ScreenAction
import dev.kestrel.commands.text.Normalizer
import dev.kestrel.safety.RecipientField
import dev.kestrel.screen.model.ScreenSnapshot
import dev.kestrel.screen.model.ScreenTree

/**
 * An e-mail's collapsed Cc and Bcc (design D14): before Kestrel asks about an e-mail, it opens them, so that the question
 * names every recipient. `ConfirmationBuilder` reads only what the screen shows, so the loop taps the expander, after the
 * safety check, like every other tap. It tells a recipient field by the safety check's own rule ([RecipientField.of]).
 */
internal object EmailCopies {
    /** The e-mail apps whose expander Kestrel knows; plan 5B adds the packages that it records. */
    val EMAIL_APPS = setOf("com.google.android.gm")

    private val EXPANDER_WORDS = setOf("show", "add") + RecipientField.entries.filter { it.isCopy }.map { it.word }

    /**
     * The tap that opens Cc and Bcc, or null: the front window of an e-mail app shows a To field and no Cc or Bcc field,
     * and exactly one clickable element that is no field has a name made only of Cc and Bcc words ("Show Cc/Bcc").
     */
    fun expand(screen: ScreenSnapshot): ScreenAction.Tap? {
        val window = ScreenTree.frontWindow(screen)?.takeIf { it.packageName in EMAIL_APPS } ?: return null
        val shown = screen.elements.filter { it.windowId == window.id }
        val fields = shown.mapNotNull(RecipientField::of)
        if (RecipientField.TO !in fields || fields.any { it.isCopy }) return null
        val expander = shown.singleOrNull { it.clickable && !it.editable && expands(ScreenTree.name(it)) } ?: return null
        val expect = Expect(expander.label, expander.className, expander.packageName, editable = false, password = false, checkable = expander.checkable)
        return ScreenAction.Tap(expander.key, expect, Press.VERIFIED)
    }

    private fun expands(name: String?): Boolean {
        val words = Normalizer.words(name.orEmpty())
        return words.isNotEmpty() && words.all { it in EXPANDER_WORDS } && words.any { RecipientField.named(it)?.isCopy == true }
    }
}
