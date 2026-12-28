package dev.kestrel.safety

import dev.kestrel.commands.phone.PhoneNumbers
import dev.kestrel.commands.text.Normalizer
import dev.kestrel.screen.model.ScreenElement
import dev.kestrel.screen.model.ScreenSnapshot

/**
 * Android's emergency-number check, which `:app` passes in: null when Android cannot tell (design D13 of sub-project 5).
 * It is given only ASCII digits, "+", "*" and "#" ([EmergencyGuard.emergencyNumber]), because Android's
 * `TelephonyManager.isEmergencyNumber` drops a digit of another script instead of reading it.
 */
fun interface EmergencyNumbers {
    fun isEmergency(digits: String): Boolean?

    companion object {
        /** Cannot tell, which counts as an emergency number wherever it matters. */
        val UNKNOWN = EmergencyNumbers { null }
    }
}

/**
 * The pure parts of plan 3C's emergency guard (design spec, section 8.7), moved from `:app`'s `CallCommands.kt` so that
 * the agent's safety check uses the same rules (design D13 of sub-project 5): R1's words, R2's phone packages and the
 * rules of a phone app's number field. `:app`'s guard calls these.
 */
object EmergencyGuard {
    /**
     * The screens of a call itself and Android's telephony, where every acting step is a call (spec 12.2): the in-call
     * screens, Telecom, the phone process, which shows the emergency dialer, and One UI's emergency dialer.
     */
    val CALL_SURFACES: Set<String> = setOf(
        "com.android.phone", "com.samsung.android.incallui", "com.android.server.telecom", "com.samsung.android.app.telephonyui",
    )

    /** The phone apps and Android's call services; `:app` adds the default phone app. */
    val PHONE_PACKAGES: Set<String> = setOf("com.android.dialer", "com.google.android.dialer", "com.samsung.android.dialer") + CALL_SURFACES

    /** The contacts apps, where a tap on a number row places a call (design D13 of sub-project 5). */
    val CONTACTS_PACKAGES: Set<String> = setOf("com.android.contacts", "com.google.android.contacts", "com.samsung.android.app.contacts")

    private val EMERGENCY_WORDS = setOf("emergency", "sos")

    // Folded and without spaces, so that "delete_button" and "deleteButton" are both "deletebutton".
    private val DELETE_IDS = setOf("deletebutton", "backspace")
    private val DELETE_NAMES = setOf("delete", "backspace", "erase")
    private const val DIGITS = ":id/digits"
    private const val KESTREL = "dev.kestrel"

    /** R1: whether the name of element [index] holds "emergency" or "sos"; never Kestrel's own windows, such as its bar. */
    fun emergencyNamed(snapshot: ScreenSnapshot, index: Int): Boolean {
        val element = snapshot.elements[index]
        if (element.packageName == KESTREL) return false
        // A view ID such as "emergencyButton" or "sos_call" splits into words.
        val id = element.viewId?.substringAfter(":id/")?.replace(Regex("([a-z])([A-Z])"), "$1 $2")
        val names = listOfNotNull(element.text, element.contentDescription, id, element.label.takeIf { element.isActionable })
        return names.any(::namesEmergency)
    }

    /** R1's words in [text], such as an OCR line under a tap at a point: "emergency" or "sos" as a whole word. */
    fun namesEmergency(text: String?): Boolean = text != null && Normalizer.words(text).any { it in EMERGENCY_WORDS }

    /**
     * Whether [element] is a phone app's number field: a text field, or a field with the view ID `digits`, which
     * Android's emergency dialer does not make editable.
     */
    fun isNumberField(element: ScreenElement): Boolean =
        (element.editable && !element.password) || isDigits(element)

    /** Whether [element] has the view ID `digits`, the number field of Android's dial pad, which phone apps keep. */
    fun isDigits(element: ScreenElement): Boolean = element.viewId?.endsWith(DIGITS) == true

    /**
     * Whether the number field [element] shows [text] as a number: the field with the view ID `digits` with any text,
     * and another text field only with a digit of any script ([Normalizer.asciiDigit]), `*` or `#` (also full-width), as
     * [PhoneNumbers.dialable] reads them, so that a name in the phone app's search box counts as none.
     */
    fun showsNumber(element: ScreenElement, text: String?): Boolean {
        if (text.isNullOrBlank() || !isNumberField(element)) return false
        return isDigits(element) || text.codePoints().anyMatch { point ->
            Normalizer.asciiDigit(point) != null || Normalizer.halfWidth(point).let { it == '*'.code || it == '#'.code }
        }
    }

    /**
     * Whether [element] is a phone app's delete key: by its view ID, or, when it takes a touch, by a whole name such as
     * "Delete" or "Backspace".
     */
    fun isDeleteKey(element: ScreenElement): Boolean = hasDeleteId(element) || ((element.clickable || element.longClickable) && isNamedDelete(element))

    /** Whether [element] is a delete key by its view ID or its name alone, also one that takes no touch now, such as a disabled one. */
    fun isNamedDelete(element: ScreenElement): Boolean =
        hasDeleteId(element) || listOfNotNull(element.text, element.contentDescription).any { Normalizer.normalize(it) in DELETE_NAMES }

    private fun hasDeleteId(element: ScreenElement): Boolean =
        element.viewId?.substringAfter(":id/")?.let { Normalizer.normalize(it).replace(" ", "") } in DELETE_IDS

    /**
     * R2's whole-number rule: whether [element]'s own text or content description is as a whole a number that Android
     * reports as an emergency number, or cannot check ([emergencyNumber]), such as a call-history row or a search result
     * "112", also with a bidirectional mark, a zero-width or narrow space, a Unicode dash or digits of another script. A
     * text with other characters is none: a time such as "08:15", which Android counts as the emergency number 08 without a
     * SIM card, a date with a word, such as "17 Nov", or a name with a number in it. A date of digits alone whose digits
     * make an emergency number, such as "9/11", counts, which only asks more.
     */
    fun showsEmergencyNumber(element: ScreenElement, emergency: (String) -> Boolean?): Boolean =
        listOfNotNull(element.text, element.contentDescription).any { emergencyNumber(it, emergency) }

    /**
     * The one emergency question of the safety rules (spec 8.7), which R2's whole-number rule, R2's number field, "call
     * X" and a `tel:` link all ask: whether [number], read as Android's call path reads it ([PhoneNumbers.dialable]), is a
     * number whose main number Android reports as an emergency number, or cannot check ([emergency] not false). Android's
     * check, [EmergencyNumbers], gets only ASCII digits, "+", "*" and "#". A text that is no number is none; a rule that
     * must fail closed on it asks [mayCall].
     */
    fun emergencyNumber(number: String, emergency: (String) -> Boolean?): Boolean {
        val digits = PhoneNumbers.dialable(number) ?: return false
        return emergency(PhoneNumbers.mainNumber(digits)) != false
    }

    /**
     * Whether Kestrel may call [number] itself (design D11 of sub-project 3): a number ([PhoneNumbers.dialable]) with at
     * least 5 digits and without "*" or "#" ([PhoneNumbers.mayAutoDial]) that Android reports as no emergency number
     * ([emergencyNumber]); when Kestrel cannot tell ([emergency] null), or [number] is no number, it may not.
     */
    fun mayCall(number: String, emergency: (String) -> Boolean?): Boolean {
        val digits = PhoneNumbers.dialable(number) ?: return false
        return PhoneNumbers.mayAutoDial(digits) && !emergencyNumber(digits, emergency)
    }

    /**
     * Whether a `tel:` link may open the dial screen with [number] (design D11 and D32 item 12 of sub-project 5): only a
     * number that Kestrel may call itself ([mayCall]), never an emergency number, one that Android cannot check, one with
     * fewer than 5 digits, or one with `*` or `#`.
     */
    fun telAllowed(number: String, emergency: EmergencyNumbers): Boolean = mayCall(number, emergency::isEmergency)
}
