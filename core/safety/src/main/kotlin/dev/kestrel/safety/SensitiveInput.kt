package dev.kestrel.safety

import dev.kestrel.screen.model.ScreenElement
import dev.kestrel.screen.model.ScreenTree

/** The kinds of private input (design spec, sections 12.2, 13.5 and 22.7.2). */
enum class SensitiveKind { PASSWORD, CREDENTIAL, DATA_SENSITIVE }

/**
 * The one definition of private input (design spec, section 22.7.2): a password field; a field that section 12.2 puts in
 * the credentials category by its names (a code, PIN, password, card number, CVV or CVC field, in English and Serbian, as
 * whole words of its label, hint, description or view ID); and an element that marks itself as data-sensitive. The
 * safety check's credentials rule reads the first two ([credentialField]); `privateInput` in `:app` reads all three.
 */
object SensitiveInput {
    private val CREDENTIAL_WORDS = setOf("code", "otp", "pin", "kod", "sifra", "lozinka", "password", "card number", "cvv", "cvc")

    /** The kind of private input that [element] is, or null. */
    fun of(element: ScreenElement): SensitiveKind? = when {
        element.password -> SensitiveKind.PASSWORD
        element.editable && namedForCredentials(element) -> SensitiveKind.CREDENTIAL
        element.dataSensitive -> SensitiveKind.DATA_SENSITIVE
        else -> null
    }

    /** Whether [element] is a field of the credentials category: a password field, or a field named for one. */
    fun credentialField(element: ScreenElement): Boolean =
        element.password || (element.editable && namedForCredentials(element))

    private fun namedForCredentials(element: ScreenElement): Boolean =
        listOf(element.label, element.hint, element.contentDescription, ScreenTree.idName(element.viewId)?.replace('_', ' '))
            .any { LabelWords.holdsWord(it, CREDENTIAL_WORDS) }
}
