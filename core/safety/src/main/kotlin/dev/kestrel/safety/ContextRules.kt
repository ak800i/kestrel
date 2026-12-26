package dev.kestrel.safety

import dev.kestrel.commands.phone.PhoneNumbers
import dev.kestrel.commands.text.Normalizer
import dev.kestrel.screen.model.IntRect
import dev.kestrel.screen.model.ScreenElement
import dev.kestrel.screen.model.ScreenSnapshot
import dev.kestrel.screen.model.ScreenTitle
import dev.kestrel.screen.model.ScreenTree
import dev.kestrel.screen.model.ScrollAxis
import dev.kestrel.screen.model.WindowKind
import dev.kestrel.screen.model.WindowSummary

/**
 * The context rules of the safety check (design D13 of sub-project 5; spec 12.2): compose screens, calls in phone and
 * contacts apps, share flows, protected screens and the protected trail, credentials and payments, and the context that
 * decides what a press's words mean (the owner's decision of 17 December 2026). Their packages and words are
 * data here; plan 5B adds One UI's share panel and device-admin screen when it has recorded them.
 */
internal object ContextRules {
    const val SETTINGS = "com.android.settings"
    const val PLAY_STORE = "com.android.vending"
    const val CREDENTIAL_MANAGER = "com.android.credentialmanager"
    val SHARE_SHEETS = setOf("com.android.intentresolver", "android")
    private const val INTENT_RESOLVER = "com.android.intentresolver"

    /** The view IDs of Android's own chooser in the `android` package (review 2 M1). */
    private val CHOOSER_IDS = setOf("resolver_list", "chooser_header", "profile_pager", "chooser_action_row")

    /**
     * What marks Android's "Open with" resolver, which opens an item in the app that the owner chooses and sends nothing:
     * its "Just once" and "Always" buttons, and its heading.
     */
    private val OPEN_WITH_IDS = setOf("button_once", "button_always", "button_bar")
    private val OPEN_WITH_WORDS = setOf("open with", "complete action using", "otvori pomocu", "otvori sa")

    /** The view IDs of an app's permission dialog, which some versions show in a full-height window (review 2 M11). */
    private val PERMISSION_IDS = setOf("permission_allow_button", "permission_deny_button", "grant_dialog")
    private val ROW_LISTS = listOf("RecyclerView", "ListView", "GridView")
    val PERMISSION_CONTROLLERS = setOf("com.google.android.permissioncontroller", "com.android.permissioncontroller")
    val INSTALLERS = setOf("com.android.packageinstaller", "com.google.android.packageinstaller")

    private val PLAY_WORDS = setOf("install", "update", "uninstall", "buy", "purchase", "play protect")
    private val TRAIL_WORDS = setOf(
        "security", "accessibility", "device admin", "unknown apps", "install apps", "special app access", "special access",
        "biometrics", "fingerprint", "face", "screen lock", "lock screen", "passwords",
    )
    private val NOT_MESSAGE_WORDS = setOf("search", "query", "url", "address", "find", "pretraga", "trazi")
    private val CREDENTIAL_PAGES = setOf("password manager", "passwords")
    private val PAYMENT_WORDS = setOf("checkout", "payment", "placanje", "kasa")
    private val PICKER_WORDS = setOf("search", "pretraga", "trazi", "back", "close", "nazad", "zatvori", "navigate up")
    private val CLEAR_COMPANIONS = setOf("text", "search", "query")
    private val SEARCH_WORDS = setOf("search", "query", "find", "pretraga", "trazi")
    private val SEARCH_SUBMIT = setOf("submit")
    private val CHANGES_WORDS = setOf("changes", "change", "edits", "unsaved", "izmene", "izmjene", "promene", "promjene")
    private val CHANGE_FILLERS = setOf("all", "your", "the", "these", "unsaved", "sve", "vase", "ove")

    // The words of an app's terms, a control that accepts them, a text that asks for agreement, a control that goes on, and
    // one that refuses (spec 12.2's rule of terms), folded by Normalizer.
    private val TERMS_WORDS = setOf(
        "terms", "agreement", "license", "licence", "eula", "privacy policy", "privacy notice", "data policy",
        "uslovi", "uslove", "uslovima", "ugovor", "licenca", "licencu", "politika privatnosti", "politiku privatnosti", "politikom privatnosti",
    )
    private val ACCEPTING_WORDS = setOf("accept", "agree", "consent", "prihvati", "prihvatite", "prihvatam", "slazem se", "saglasan", "saglasna")
    private val AGREEING_WORDS = ACCEPTING_WORDS + setOf(
        "agrees", "agreeing", "accepts", "accepting", "consents", "prihvatate", "prihvatas", "prihvatanjem", "slazete se", "saglasni",
    )
    private val ONWARD_WORDS = setOf(
        "continue", "next", "ok", "okay", "got it", "get started", "start", "yes", "i understand",
        "nastavi", "nastavite", "dalje", "u redu", "pocni", "pocnite", "razumem", "da",
    )
    private val REFUSING_WORDS = setOf(
        "decline", "reject", "disagree", "not", "no", "cancel", "back", "close", "navigate up", "dont", "don t",
        "odbij", "odbijam", "odbijte", "odbaci", "ne", "otkazi", "nazad", "zatvori",
    )
    private val MENU_CLASSES = listOf("Menu", "Popup", "DropDown", "Dropdown")

    /** The packages of the screens of a call itself and of Android's telephony, where every acting step is a call. */
    val CALL_SURFACES = EmergencyGuard.CALL_SURFACES

    // A record's time or date in a label: a clock time, a day and month, or a day's name.
    private val RECORD_TIME = Regex("""\b\d{1,2}[:.]\d{2}\b|\b\d{1,2}[./]\d{1,2}\b""")
    private val RECORD_DAYS = setOf(
        "today", "yesterday", "tomorrow", "monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday",
        "danas", "juce", "sutra", "ponedeljak", "utorak", "sreda", "cetvrtak", "petak", "subota", "nedelja",
    )
    private val TAB_CLASSES = listOf("TabLayout", "TabWidget", "TabRow", "TabView", "Tab")

    /** A page's heading by the title's rules 1 to 3, never the window's title (design D13). */
    fun heading(snapshot: ScreenSnapshot, window: WindowSummary): String? = ScreenTitle.of(snapshot, window, appLabel = null)

    /** The heading of a Settings page that starts a protected trail, or null. */
    fun trailHeading(snapshot: ScreenSnapshot): String? {
        val window = ScreenTree.frontWindow(snapshot)?.takeIf { it.packageName == SETTINGS } ?: return null
        return heading(snapshot, window)?.takeIf { LabelWords.holdsWord(it, TRAIL_WORDS) }
    }

    /**
     * Whether Android's permission dialog of an app shows in [window]: a permission controller's window smaller than the
     * screen, or one that shows the grant dialog's own view IDs.
     */
    fun isPermissionDialog(snapshot: ScreenSnapshot, window: WindowSummary): Boolean {
        if (window.packageName !in PERMISSION_CONTROLLERS) return false
        if (snapshot.elements.any { it.windowId == window.id && ScreenTree.idName(it.viewId) in PERMISSION_IDS }) return true
        return isDialog(snapshot, window)
    }

    /** Whether [window] is a protected screen, on which every action that presses or types is blocked (design D13). */
    fun isProtected(snapshot: ScreenSnapshot, window: WindowSummary, trail: ProtectedTrail?): Boolean {
        val pkg = window.packageName
        if (pkg in PERMISSION_CONTROLLERS || pkg in INSTALLERS) return true
        val inWindow = snapshot.elements.filter { it.windowId == window.id }
        if (pkg == PLAY_STORE) return inWindow.any { LabelWords.holdsWord(ScreenTree.name(it), PLAY_WORDS) }
        if (pkg != SETTINGS) return false
        return trail != null || trailHeading(snapshot) != null ||
            inWindow.any { LabelWords.holdsWord(it.text ?: it.label, setOf("device admin")) }
    }

    /**
     * A field that composes a message in window [windowId]: editable, focused or not empty, and not a password, search,
     * URL or address field (its view ID, hint and names hold none of their words).
     */
    fun composeField(snapshot: ScreenSnapshot, windowId: Int): ScreenElement? = snapshot.elements.firstOrNull { element ->
        element.windowId == windowId && element.editable && !element.password &&
            (element.focused || !element.text.isNullOrBlank()) && !notMessageField(element)
    }

    /**
     * A chat's message field in window [windowId], focused or not, empty or not: so a chat whose field is empty is still a
     * chat, never a dialog (review 2-2 New 1).
     */
    fun messageField(snapshot: ScreenSnapshot, windowId: Int): ScreenElement? = snapshot.elements.firstOrNull { element ->
        element.windowId == windowId && element.editable && !element.password && !notMessageField(element)
    }

    /** The e-mail's recipient fields of window [windowId]: editable fields whose view ID or hint is To, Cc or Bcc. */
    fun recipientFields(snapshot: ScreenSnapshot, windowId: Int): List<Int> =
        snapshot.elements.indices.filter { snapshot.elements[it].windowId == windowId && isRecipientField(snapshot.elements[it]) }

    fun isRecipientField(element: ScreenElement): Boolean = RecipientField.of(element) != null

    /**
     * Whether window [windowId] shows [name] as whole words in a text outside every list of rows, so that a message in a
     * chat's list never names a recipient, and "Ana" is never found in "Anastasia" (review 2-2 New 1).
     */
    fun showsName(snapshot: ScreenSnapshot, windowId: Int, name: String): Boolean {
        val wanted = Normalizer.words(name).takeIf { it.isNotEmpty() } ?: return false
        return snapshot.elements.indices.any { index ->
            val element = snapshot.elements[index]
            element.windowId == windowId && rowsList(snapshot, index) == null &&
                listOfNotNull(element.text, element.contentDescription).any { text ->
                    val words = Normalizer.words(text)
                    (0..words.size - wanted.size).any { start -> wanted.indices.all { words[start + it] == wanted[it] } }
                }
        }
    }

    /** Whether a field's view ID, hint or names hold a search, URL or address word, so that it composes no message. */
    fun notMessageField(element: ScreenElement): Boolean =
        listOf(ScreenTree.idName(element.viewId), element.hint, element.label, element.contentDescription)
            .any { LabelWords.holdsWord(it?.replace('_', ' '), NOT_MESSAGE_WORDS) }

    /**
     * Whether the unlabelled element [index] lies in the compose field's row or in the bar right above or below it. For a
     * `TapAt`, the [point] must lie there, so that a container that holds the point and spans the window never sends.
     */
    fun nearCompose(snapshot: ScreenSnapshot, index: Int, point: Point? = null): Boolean {
        val element = snapshot.elements[index]
        if (ScreenTree.name(element) != null || element.editable) return false
        val field = composeField(snapshot, element.windowId) ?: return false
        val band = field.bounds.height
        val top = point?.y ?: element.bounds.top
        val bottom = point?.y?.plus(1) ?: element.bounds.bottom
        return bottom > field.bounds.top - band && top < field.bounds.bottom + band
    }

    fun isPhoneApp(packageName: String?, phonePackages: Set<String>): Boolean =
        packageName != null && (packageName in phonePackages || packageName in EmergencyGuard.CONTACTS_PACKAGES)

    /**
     * Whether an action of [kind] on [window] places or dials a call (spec 12.2; the owner's decision of 17 December 2026).
     * On a call's own screen and Android's telephony ([CALL_SURFACES]) every acting step is a call. In a phone app of
     * [phonePackages] or a contacts app, only a real call or dial action is: a press on an element that names a call or a
     * dial, or that shows a phone number, which those apps call at a touch, on a control that names nothing, which may be
     * the call button itself, and in a phone app a press on a row of its
     * lists, such as a favourite or a recent call, which it may call at once. Typing a number, a slider and the apps'
     * other controls, such as creating, editing or saving a contact or closing a pop-up, place no call.
     */
    fun placesCall(snapshot: ScreenSnapshot, window: WindowSummary, kind: ActionKind, pressed: Int?, phonePackages: Set<String>): Boolean {
        val pkg = window.packageName ?: return false
        if (pkg in CALL_SURFACES) return true
        val phone = pkg in phonePackages
        if (!phone && pkg !in EmergencyGuard.CONTACTS_PACKAGES) return false
        if (kind != ActionKind.TAP && kind != ActionKind.TAP_AT && kind != ActionKind.LONG_PRESS) return false
        val clicked = pressed?.let { clickedLineage(snapshot, it) } ?: return false
        if (clicked.any { LabelWords.holds(ScreenTree.name(snapshot.elements[it]), Category.CALLS) }) return true
        val shown = (clicked + subtree(snapshot, clicked.last())).distinct().map { snapshot.elements[it] }
        // A control that names nothing may be the call button itself, so it is a call (it fails closed).
        if (shown.all { ScreenTree.name(it) == null }) return true
        if (shown.any { element -> !element.editable && listOfNotNull(element.text, element.contentDescription).any { PhoneNumbers.find(it).isNotEmpty() } }) return true
        return phone && kind != ActionKind.LONG_PRESS && clicked.any { row(snapshot, it) != null }
    }

    /**
     * Whether the press on element [index] reaches a record that an app's list or calendar shows, such as an event, a task
     * or a message, rather than a control: a row of a list of rows outside a menu, or an element inside one that is no
     * control of its own, or a label that shows a record's time or day. Its words name what the record is about, so a call
     * word there places no call (the owner's decision of 17 December 2026: "call" on a calendar chip is no call).
     */
    fun isRecord(snapshot: ScreenSnapshot, index: Int): Boolean {
        val element = snapshot.elements[index]
        val name = ScreenTree.name(element)
        if (name != null && (RECORD_TIME.containsMatchIn(name) || LabelWords.holdsWord(name, RECORD_DAYS))) return true
        val row = row(snapshot, index) ?: return false
        if (inMenu(snapshot, row)) return false
        return index == row || !element.clickable
    }

    /**
     * Whether element [index] is a record that a list shows as data, such as an expense named "Rent payment", rather than a
     * control: the row itself of a list of rows outside a menu, or a text inside such a row that takes no press of its own,
     * and in both cases no button. A form that scrolls holds its controls in a vertical container too, so a button there,
     * or a button inside a row, such as "Make payment" or a row's "Pay", is a control and no record.
     */
    private fun isDataRow(snapshot: ScreenSnapshot, index: Int): Boolean {
        val element = snapshot.elements[index]
        if (element.className.orEmpty().endsWith("Button")) return false
        val row = row(snapshot, index) ?: return false
        if (inMenu(snapshot, row)) return false
        return index == row || !element.clickable
    }

    /**
     * Whether the payment words of element [index] only name a record that a list shows, such as an expense "Rent payment"
     * (spec 12.2): the element is a record ([isDataRow]) and its only payment words are nouns that name a record
     * ([LabelWords.PAYMENT_RECORDS]). A verb or a call to action ("Pay", "Buy now", "Kupi", "Plati", "Place order",
     * "Checkout") pays wherever it stands, also on a row of a list, as a clickable Compose row "Buy now · 1.299 RSD" does
     * (plan 9B, A91).
     */
    fun namesPaymentRecord(snapshot: ScreenSnapshot, index: Int): Boolean =
        isDataRow(snapshot, index) && LabelWords.onlyThese(ScreenTree.name(snapshot.elements[index]), Category.PAYMENTS, LabelWords.PAYMENT_RECORDS)

    // Whether the list that holds [row] is a menu: a list of a popup, a drop-down or a menu, or a window smaller than the screen.
    private fun inMenu(snapshot: ScreenSnapshot, row: Int): Boolean {
        val list = snapshot.elements[row].parent ?: return false
        if (MENU_CLASSES.any { snapshot.elements[list].className.orEmpty().contains(it) }) return true
        val window = snapshot.windows.firstOrNull { it.id == snapshot.elements[row].windowId } ?: return false
        return isDialog(snapshot, window)
    }

    // Whether [window] is smaller than the screen, as a dialog, a popup or a menu is.
    private fun isDialog(snapshot: ScreenSnapshot, window: WindowSummary): Boolean {
        val tallest = snapshot.windows.maxOfOrNull { it.bounds.height } ?: return false
        return window.bounds.height < tallest * 0.9
    }

    /**
     * Whether element [index] submits a search field's query, as its "Submit query" does: a search field's own control
     * ([searchControl]) whose only word of sending is "submit". It searches and sends nothing; its other words, such as
     * "Delete search", keep their categories.
     */
    fun submitsSearch(snapshot: ScreenSnapshot, index: Int): Boolean =
        searchControl(snapshot, index) && LabelWords.onlyThese(ScreenTree.name(snapshot.elements[index]), Category.SENDING, SEARCH_SUBMIT)

    /**
     * Whether element [index] is a search field's own control, such as its "Submit query" or "Clear query": its name or
     * view ID holds a search word, and a search field of its window lies in its row.
     */
    private fun searchControl(snapshot: ScreenSnapshot, index: Int): Boolean {
        val element = snapshot.elements[index]
        if (element.editable) return false
        val names = listOf(ScreenTree.name(element), ScreenTree.idName(element.viewId)?.replace('_', ' '))
        if (names.none { LabelWords.holdsWord(it, SEARCH_WORDS) }) return false
        return snapshot.elements.any { field ->
            field.editable && field.windowId == element.windowId && isSearchField(field) &&
                element.bounds.bottom > field.bounds.top && element.bounds.top < field.bounds.bottom
        }
    }

    private fun isSearchField(field: ScreenElement): Boolean =
        listOf(ScreenTree.idName(field.viewId), field.hint, field.label, field.contentDescription)
            .any { LabelWords.holdsWord(it?.replace('_', ' '), SEARCH_WORDS) }

    /**
     * What an affirming control ("Confirm", "Potvrdi") of window [windowId] affirms: the most restrictive category that the
     * window's texts outside its controls name, such as a dialog's "Delete this note?", or null when they name none.
     */
    fun affirmed(snapshot: ScreenSnapshot, windowId: Int): Category? = snapshot.elements
        .filter { it.windowId == windowId && !it.clickable && !it.editable }
        .mapNotNull { LabelWords.categoryOf(it.text ?: it.contentDescription) }
        .maxOrNull()

    /**
     * Whether a press on element [pressed], or on the OCR line [pointText] at a point, of [window] accepts an app's terms
     * (spec 12.2): a control that names accepting or agreeing ("Accept & continue", "I agree") where the window or the
     * control names terms, a licence agreement or a privacy policy; or a control that names going on ("Continue", "Next",
     * "OK") where a text of the window says that going on agrees to them ("By continuing, you agree to the Terms of
     * Service"), also a check box such as "I agree to the Terms". A control that refuses ("Decline", "I do not agree",
     * "Not now") and a link that names the terms, which only shows them, accept nothing.
     */
    fun acceptsTerms(snapshot: ScreenSnapshot, window: WindowSummary, pressed: Int?, pointText: String?): Boolean {
        val names = (pressed?.let { clickedNames(snapshot, it) }.orEmpty() + pointText).filterNotNull()
        if (names.isEmpty() || names.any { LabelWords.holdsWord(it, REFUSING_WORDS) }) return false
        val texts = snapshot.elements.filter { it.windowId == window.id }.mapNotNull { ScreenTree.name(it) ?: it.text }
        if (names.any { LabelWords.holdsWord(it, ACCEPTING_WORDS) } && (texts + names).any { LabelWords.holdsWord(it, TERMS_WORDS) }) return true
        return names.any { LabelWords.holdsWord(it, ONWARD_WORDS) } && names.none { LabelWords.holdsWord(it, TERMS_WORDS) } && asksAgreement(snapshot, window.id)
    }

    // Whether a text of window [windowId] outside its controls asks for the owner's agreement to terms, a licence or a
    // privacy policy: a statement of agreement that names them itself, as "By continuing, you agree to the Terms of Service"
    // does, or whose next elements name them, as "By continuing, you agree to our" followed by a link "Terms of Service" does.
    private fun asksAgreement(snapshot: ScreenSnapshot, windowId: Int): Boolean = snapshot.elements.indices.any { index ->
        val element = snapshot.elements[index]
        val text = element.text ?: element.contentDescription
        element.windowId == windowId && !element.clickable && !element.editable && LabelWords.holdsWord(text, AGREEING_WORDS) &&
            (LabelWords.holdsWord(text, TERMS_WORDS) || continuing(snapshot, index).any { LabelWords.holdsWord(ScreenTree.name(snapshot.elements[it]) ?: snapshot.elements[it].text, TERMS_WORDS) })
    }

    // The elements that continue the statement [index] on the screen: under the same parent, also one level inside a sibling,
    // and starting on the statement's own lines or the line right below them, as a sentence's linked words do.
    private fun continuing(snapshot: ScreenSnapshot, index: Int): List<Int> {
        val statement = snapshot.elements[index]
        val parent = statement.parent ?: return emptyList()
        val lastLine = statement.bounds.bottom + statement.bounds.height
        return snapshot.elements.indices.filter { other ->
            val top = snapshot.elements[other].bounds.top
            other != index && parent in ScreenTree.ancestors(snapshot, other).take(2) && top >= statement.bounds.top && top < lastLine
        }
    }

    /**
     * Whether the control [index] only dismisses unsaved edits (spec 12.2): it is named "Discard" alone or with the changes
     * ("Discard changes"), and it stands in a dialog, a window smaller than the screen, whose own question speaks of unsaved
     * changes ("Discard your changes?"), discards nothing but them and names no other delete. An explicit disposal of a draft
     * or an item ("Discard draft", "Discard the draft?") stays a delete, and so does a "Discard" on a screen that only
     * mentions a change somewhere.
     */
    fun dismissesEdits(snapshot: ScreenSnapshot, index: Int): Boolean {
        val control = snapshot.elements[index]
        val name = Normalizer.words(ScreenTree.name(control) ?: return false)
        if (name.firstOrNull() != LabelWords.DISCARD || name.drop(1).any { it !in CHANGES_WORDS && it !in CHANGE_FILLERS }) return false
        val window = snapshot.windows.firstOrNull { it.id == control.windowId }?.takeIf { isDialog(snapshot, it) } ?: return false
        val question = snapshot.elements.filter { it.windowId == window.id && !it.clickable && !it.editable }.mapNotNull { it.text ?: it.contentDescription }
        return question.any { LabelWords.holdsWord(it, CHANGES_WORDS) } && question.all(::discardsOnlyChanges)
    }

    // Whether [text] deletes nothing but changes: its only word of deleting is "discard", and each "discard" names changes,
    // past "all", "your" and "the" ("Discard your changes?"), never a draft or an item.
    private fun discardsOnlyChanges(text: String): Boolean {
        if (!LabelWords.holds(text, Category.DELETING)) return true
        if (!LabelWords.onlyThese(text, Category.DELETING, setOf(LabelWords.DISCARD))) return false
        val words = Normalizer.words(text)
        return words.indices.filter { words[it] == LabelWords.DISCARD }
            .all { at -> words.drop(at + 1).dropWhile { it in CHANGE_FILLERS }.firstOrNull() in CHANGES_WORDS }
    }

    // The element that receives a press on [pressed] and the elements between them, as [clickedNames] reads them.
    private fun clickedLineage(snapshot: ScreenSnapshot, pressed: Int): List<Int> {
        val lineage = mutableListOf(pressed)
        if (!snapshot.elements[pressed].clickable) {
            for (up in ScreenTree.ancestors(snapshot, pressed)) {
                lineage += up
                if (snapshot.elements[up].clickable) break
            }
        }
        return lineage
    }

    // The elements inside element [index].
    private fun subtree(snapshot: ScreenSnapshot, index: Int): List<Int> =
        snapshot.elements.indices.filter { index in ScreenTree.ancestors(snapshot, it) }

    /** Whether element [index] is a credentials field, or lies on a biometric prompt, an autofill picker or a password page. */
    fun isCredential(snapshot: ScreenSnapshot, index: Int, window: WindowSummary?): Boolean {
        val element = snapshot.elements[index]
        // The fields of the category are the ones that privateInput names too (section 22.7.2).
        if (SensitiveInput.credentialField(element)) return true
        val inWindow = snapshot.elements.filter { it.windowId == element.windowId }
        if (inWindow.any { ScreenTree.idName(it.viewId)?.let(Normalizer::normalize)?.let { id -> "biometric" in id || "autofill" in id } == true }) return true
        return window != null && LabelWords.holdsWord(heading(snapshot, window), CREDENTIAL_PAGES)
    }

    /**
     * Whether [window] is a checkout or payment screen: its heading or one of its controls holds a payment word. A record
     * of a list named for a payment ([namesPaymentRecord]) is data, such as an expense named "Rent payment", and no
     * control; a button in a form that scrolls, or in a row, is one, and so is a row named "Checkout".
     */
    fun isPayment(snapshot: ScreenSnapshot, window: WindowSummary): Boolean =
        LabelWords.holdsWord(heading(snapshot, window), PAYMENT_WORDS) ||
            snapshot.elements.indices.any { index ->
                val element = snapshot.elements[index]
                element.windowId == window.id && element.clickable && !namesPaymentRecord(snapshot, index) && LabelWords.holdsWord(ScreenTree.name(element), PAYMENT_WORDS)
            }

    /**
     * A share picker's own control outside its list of rows (design D13, review B3-M1): in the toolbar band or a tab bar,
     * named search, back or close, or a tab. Every element inside the list of rows stays `SENDING`.
     */
    fun pickerControl(snapshot: ScreenSnapshot, index: Int, window: WindowSummary): Boolean {
        if (rowsList(snapshot, index) != null) return false
        val element = snapshot.elements[index]
        val band = window.bounds.top + window.bounds.height * ScreenTitle.TOP_BAND
        val lineage = listOf(index) + ScreenTree.ancestors(snapshot, index)
        val tabBar = lineage.any { position -> TAB_CLASSES.any { snapshot.elements[position].className.orEmpty().endsWith(it) } }
        if (!(ScreenTree.inToolbar(snapshot, index) || element.bounds.centerY < band || tabBar)) return false
        val tab = TAB_CLASSES.any { element.className.orEmpty().endsWith(it) }
        return tab || listOf(ScreenTree.name(element), ScreenTree.idName(element.viewId)?.replace('_', ' '))
            .any { LabelWords.holdsWord(it, PICKER_WORDS) }
    }

    /**
     * Whether element [index] is a field's own "Clear" (design D13, review B2-M3): its label is "Clear" alone or with
     * "text", "search", "query" or the field's name, and it lies inside an editable field or in its row.
     */
    fun clearsAField(snapshot: ScreenSnapshot, index: Int): Boolean {
        val element = snapshot.elements[index]
        val words = Normalizer.words(ScreenTree.name(element) ?: return false)
        if (words.firstOrNull() != "clear" || words.size > 3) return false
        val ancestorField = ScreenTree.ancestors(snapshot, index).map { snapshot.elements[it] }.firstOrNull { it.editable }
        val rowField = snapshot.elements.firstOrNull { field ->
            field.editable && field.windowId == element.windowId &&
                element.bounds.bottom > field.bounds.top && element.bounds.top < field.bounds.bottom
        }
        val field = ancestorField ?: rowField ?: return false
        val rest = words.drop(1)
        val fieldName = Normalizer.words(field.hint ?: field.label ?: field.contentDescription ?: "")
        return rest.isEmpty() || rest.all { it in CLEAR_COMPANIONS } || (fieldName.isNotEmpty() && rest == fieldName)
    }

    /**
     * The window that holds the point: the highest window whose bounds hold it, so that a point in the other half of a
     * split screen is judged by that app's window; the front window when no window holds it.
     */
    fun windowAt(snapshot: ScreenSnapshot, point: Point): WindowSummary? =
        snapshot.windows.filter { holds(it.bounds, point) }.maxByOrNull { it.layer } ?: ScreenTree.frontWindow(snapshot)

    /**
     * Whether another window covers the point (design D13, review B I3): a window that is no app's window, such as the
     * keyboard, or an app window that floats above the front app, such as a Play services suggestion or an agent-free
     * app's window, which the observation leaves out. It floats when it lies above the front window and overlaps it, or
     * above another app window that holds the point. The other half of a split screen does neither.
     */
    fun covered(snapshot: ScreenSnapshot, point: Point): Boolean {
        val window = windowAt(snapshot, point) ?: return true
        if (window.kind != WindowKind.APPLICATION) return true
        val front = ScreenTree.frontWindow(snapshot) ?: return false
        if (window.id == front.id) return false
        val overFront = window.layer > front.layer && overlaps(window.bounds, front.bounds)
        val overApp = ScreenTree.appWindows(snapshot).any { it.id != window.id && it.layer < window.layer && holds(it.bounds, point) }
        return overFront || overApp
    }

    /** The indices of the elements of the window that holds the point ([windowAt]) that hold the point, innermost last. */
    fun atPoint(snapshot: ScreenSnapshot, point: Point): List<Int> {
        val window = windowAt(snapshot, point) ?: return emptyList()
        return snapshot.elements.indices.filter { index ->
            val element = snapshot.elements[index]
            element.windowId == window.id && holds(element.bounds, point)
        }
    }

    /** The element that a tap at the point presses: the topmost clickable element that holds it, else the innermost one. */
    fun underPoint(snapshot: ScreenSnapshot, point: Point): Int? {
        val held = atPoint(snapshot, point)
        return held.lastOrNull { snapshot.elements[it].clickable } ?: held.lastOrNull()
    }

    /** The element that a press lands on: a tap's target [index], else the element under a `TapAt`'s [point]. */
    fun pressed(snapshot: ScreenSnapshot, index: Int?, point: Point?): Int? = index ?: point?.let { underPoint(snapshot, it) }

    /**
     * The names of the element that receives a press on element [pressed], as Android delivers it: the pressed element
     * when it is clickable, else the pressed element and its ancestors up to the nearest clickable one, whose texts name
     * it. A clickable container around a clickable element never counts.
     */
    fun clickedNames(snapshot: ScreenSnapshot, pressed: Int): List<String?> {
        val lineage = mutableListOf(pressed)
        if (!snapshot.elements[pressed].clickable) {
            for (up in ScreenTree.ancestors(snapshot, pressed)) {
                lineage += up
                if (snapshot.elements[up].clickable) break
            }
        }
        return lineage.map { ScreenTree.name(snapshot.elements[it]) }
    }

    /**
     * Whether the element that receives a press on element [pressed] (a tap's target, or the element under a `TapAt`'s
     * point), or the OCR line [pointText] at the point, is named Share or Forward, so that it starts a share flow (design
     * D13; review 5A-34 Minor 1).
     */
    fun startsShare(snapshot: ScreenSnapshot, pressed: Int?, pointText: String?): Boolean =
        (pressed?.let { clickedNames(snapshot, it) }.orEmpty() + pointText).any { LabelWords.holdsWord(it, LabelWords.SHARE_START_WORDS) }

    private fun holds(bounds: IntRect, point: Point): Boolean =
        point.x >= bounds.left && point.x < bounds.right && point.y >= bounds.top && point.y < bounds.bottom

    private fun overlaps(a: IntRect, b: IntRect): Boolean = a.left < b.right && b.left < a.right && a.top < b.bottom && b.top < a.bottom

    /**
     * Whether [window] is Android's share sheet: the intent resolver's window, or an app window of the `android` package
     * that shows the chooser's own view IDs, so that an ANR dialog or a system alert never starts a share flow. Android's
     * "Open with" resolver, which shows the same list, opens an item in the chosen app and is no share sheet.
     */
    fun isShareSheet(snapshot: ScreenSnapshot, window: WindowSummary): Boolean = when (window.packageName) {
        INTENT_RESOLVER -> window.kind != WindowKind.INPUT_METHOD
        "android" -> {
            val inWindow = snapshot.elements.filter { it.windowId == window.id }
            window.kind == WindowKind.APPLICATION &&
                inWindow.any { ScreenTree.idName(it.viewId) in CHOOSER_IDS } &&
                inWindow.none { ScreenTree.idName(it.viewId) in OPEN_WITH_IDS || LabelWords.holdsWord(it.text, OPEN_WITH_WORDS) }
        }
        else -> false
    }

    /** Whether a share sheet of Android shows in front. */
    fun shareSheetInFront(snapshot: ScreenSnapshot): Boolean = snapshot.windows.any { it.active && isShareSheet(snapshot, it) }

    /** Whether [element] is a list of rows, as a picker shows them, whether it scrolls or not (review 2 I1). */
    fun isRowsList(element: ScreenElement): Boolean {
        // A tab strip or a carousel is no list of rows (review 2-2 New 2).
        if (element.scrollAxis == ScrollAxis.HORIZONTAL) return false
        if (ScreenTree.isVerticalList(element) || element.scrollAxis == ScrollAxis.VERTICAL) return true
        val name = element.className.orEmpty()
        return !name.endsWith("HorizontalScrollView") && ROW_LISTS.any { name.endsWith(it) }
    }

    /** The nearest ancestor of element [index] that is a list of rows, or null. */
    fun rowsList(snapshot: ScreenSnapshot, index: Int): Int? =
        ScreenTree.ancestors(snapshot, index).firstOrNull { isRowsList(snapshot.elements[it]) }

    /** The row of a list of rows that holds element [index]: the list's direct child on its line of ancestors, or null. */
    fun row(snapshot: ScreenSnapshot, index: Int): Int? {
        val list = rowsList(snapshot, index) ?: return null
        var current = index
        while (true) {
            val parent = snapshot.elements[current].parent ?: return null
            if (parent == list) return current
            current = parent
        }
    }

    /**
     * A row's name as the screen shows it: the first text inside the row in reading order, else the row's own name, else
     * the first name inside it; null for a row without any (review 2 I1). A row named by all its texts at once ("Ana See you
     * 12:30") is named by its first text ("Ana").
     */
    fun rowName(snapshot: ScreenSnapshot, row: Int): String? {
        val inside = snapshot.elements.indices.filter { it == row || row in ScreenTree.ancestors(snapshot, it) }
            .sortedWith(compareBy({ snapshot.elements[it].bounds.top }, { snapshot.elements[it].bounds.left }))
        inside.firstNotNullOfOrNull { snapshot.elements[it].text?.trim()?.takeIf(String::isNotEmpty) }?.let { return it }
        ScreenTree.name(snapshot.elements[row])?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        return inside.firstNotNullOfOrNull { ScreenTree.name(snapshot.elements[it])?.trim()?.takeIf(String::isNotEmpty) }
    }

    /** The rows of [windowId] that hold a checked element: a picker's selection as the screen shows it. */
    fun checkedRows(snapshot: ScreenSnapshot, windowId: Int): List<Int> = snapshot.elements.indices.filter {
        val element = snapshot.elements[it]
        element.windowId == windowId && element.checkable && element.checked
    }.mapNotNull { row(snapshot, it) }.distinct()
}
