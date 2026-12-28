package dev.kestrel.safety

import dev.kestrel.commands.text.ByteSize
import dev.kestrel.commands.text.Normalizer
import dev.kestrel.screen.model.IntRect
import dev.kestrel.screen.model.ScreenElement
import dev.kestrel.screen.model.ScreenSnapshot
import dev.kestrel.screen.model.ScreenTitle
import dev.kestrel.screen.model.ScreenTree
import dev.kestrel.screen.model.WindowSummary
import java.net.URI
import java.net.URISyntaxException

/**
 * Builds each confirmation from the screen, never from the model's words (design D14 of sub-project 5; spec 12.4). A
 * question names the recipient as the screen shows it (a chat's title by the title's rules 1, 2 and 4 only, because rule 3
 * could be a message that an attacker wrote; in a share flow the rows, the chat or the dialog that the screen shows at
 * the moment of the send; in an e-mail every address and name of To, Cc and Bcc, also after a share flow led to it), the
 * app by its launcher label (or its package's last part; in split screen, the package of the window that holds the
 * action), and the content as the screen shows it, a placeholder or a vault value that the task typed by its
 * kind; a long content is cut on the voice and shown whole on the card. A tap at a point is confirmed with the element
 * under the point, so that the check after the yes sees another element when the screen moved under it. A link that needs the owner's
 * yes names its host and the app that opens it, both read from the link and the activity that `:app` resolved for it,
 * never from the model's words. A page that Kestrel fetches without showing it names its host, and the card shows the whole
 * address, which the voice leaves out (spec 12.1, D55). When the code cannot fill a
 * question (no title, a title that is the app's name, a field that it cannot read, a recipient that it cannot parse), it
 * hands over instead of asking. A question says nothing of how to answer it: the channel that speaks it adds the ending that
 * fits what listens then (`QuestionEnding`), and the card has its buttons.
 */
object ConfirmationBuilder {
    private const val SPOKEN_LIMIT = 200
    private val BREAKS = Regex("[\\p{Cntrl}\\p{Cf}\u2028\u2029]+")
    private const val LINK_UNKNOWN = "I can't tell where this link goes. Please open it yourself if you want it, then say 'Kestrel, continue'."

    fun build(proposal: Proposal, screen: ScreenSnapshot, category: Category, task: TaskSafety, why: String? = null): Decision {
        val index = proposal.targetKey?.let { key -> screen.elements.indexOfFirst { it.key == key }.takeIf { it >= 0 } }
        val element = index?.let { screen.elements[it] }
        val point = proposal.point.takeIf { element == null }
        val window = screen.windows.firstOrNull { it.id == element?.windowId }
            ?: point?.let { ContextRules.windowAt(screen, it) } ?: ScreenTree.frontWindow(screen)
        // In split screen the action can be in the other app's window: the front app's label never names it, and never
        // takes part in the title's rule 4 there (review fix-5a-34's note).
        val front = ScreenTree.frontWindow(screen)
        val label = proposal.frontAppLabel.takeIf { window == null || front == null || window.packageName == front.packageName }
        val app = appName(label, window?.packageName)
        val prefix = why?.let { "$it " }.orEmpty()
        // The element that the press lands on: the target, or the element under a point, which the check after the yes
        // compares, so that a list that moved under the point is another target (design D14).
        val pressed = ContextRules.pressed(screen, index, point)
        val targetKey = proposal.targetKey ?: pressed?.let { screen.elements[it].key }
        val targetBounds = (element ?: pressed?.let { screen.elements[it] })?.bounds
        fun ask(body: String, content: String?, recipients: List<String> = emptyList(), omits: Boolean = false): Decision {
            val question = prefix + body
            return Decision.Confirm(
                Confirmation(question, spoken(prefix, body, content), category, recipients, app, content, targetKey, targetBounds, omits),
            )
        }
        when (proposal.kind) {
            ActionKind.SHARE_MEDIA -> {
                val receiver = appName(proposal.receivingAppLabel, proposal.receivingPackage)
                return ask("Open $receiver's share screen with ${items(proposal.shareCount)}?", null, omits = true)
            }
            ActionKind.COMPOSE_SMS -> return ask("Open the messages app with a text message?", null)
            ActionKind.ADD_CONTACT -> {
                val name = proposal.contactName.orEmpty()
                val number = proposal.contactNumber.orEmpty()
                return ask("Add the contact '$name' with the number $number?", "$name $number")
            }
            ActionKind.DELETE_CONTACT -> {
                val name = proposal.contactName.orEmpty()
                return ask("Delete the contact '$name'${proposal.contactNumber?.let { " ($it)" }.orEmpty()}?", name)
            }
            ActionKind.MOVE_FILE -> return ask(moves(proposal.file), proposal.file?.name?.let(::oneLine))
            ActionKind.DELETE_FILE -> return ask(deletes(proposal.file), proposal.file?.name?.let(::oneLine))
            ActionKind.SET_SLIDER -> {
                val percent = proposal.percent ?: 0
                return ask("Set '${element?.let { ScreenTree.name(it) } ?: "the slider"}' to $percent% in $app?", "$percent")
            }
            ActionKind.OPEN_URL, ActionKind.OPEN_DEEP_LINK -> return link(proposal, prefix, category)
            ActionKind.FETCH_URL -> return fetch(proposal, prefix, category)
            ActionKind.SEARCH_WEB -> {
                val query = proposal.text.orEmpty()
                return ask("Search the web for '$query'? The search service gets these words.", query)
            }
            ActionKind.TYPE -> {
                val text = Placeholders.forConfirmation(proposal.text.orEmpty())
                val field = element?.let { it.hint ?: it.contentDescription ?: it.label } ?: "the field"
                return ask("Type '$text' into '$field' in $app?", text)
            }
            else -> Unit
        }
        val name = element?.let { ScreenTree.name(it) }
        val flow = task.shareFlow
        if (flow == null && ContextRules.startsShare(screen, pressed, proposal.pointText)) {
            // In a chat, some such buttons share with that chat at once (review 2 M7).
            val chat = window?.takeIf { ContextRules.messageField(screen, it.id) != null }
                ?.let { ScreenTitle.of(screen, it, label, withRule3 = false) }
                ?.takeIf { !sameName(it, label) }
            if (chat != null) return ask("Share this from $app? It may go to $chat at once.", null, listOf(chat), omits = true)
            return ask("Share this from $app? You'll choose the chat next.", null)
        }
        if (category == Category.SENDING && window != null) {
            val handOver = Decision.HandOver(HandOver.of(HandOverKind.RECIPIENT))
            // An e-mail names its recipients in To, Cc and Bcc, also when a share flow led to it (Gmail's Forward; D14).
            val fields = ContextRules.recipientFields(screen, window.id)
            if (fields.isNotEmpty()) return email(screen, window, fields, targetKey, targetBounds, prefix, category, app, task) ?: handOver
            if (flow != null) {
                val recipients = flowRecipients(screen, pressed, window, flow, proposal.receivingAppLabel ?: label) ?: return handOver
                val what = flow.count?.let { items(it) } ?: "this"
                // A target of Android's share sheet is an app or a direct-share chat (review 2 M9).
                if (ContextRules.isShareSheet(screen, window)) return ask("Share $what with ${recipients.joinToString(" and ")}?", what, recipients, omits = true)
                val receiver = appName(proposal.receivingAppLabel ?: label, flow.receivingPackage)
                return ask("Send $what to ${recipients.joinToString(" and ")} on $receiver?", what, recipients, omits = true)
            }
            val title = ScreenTitle.of(screen, window, label, withRule3 = false)
                ?.takeIf { !sameName(it, label) } ?: return handOver
            val text = composeField(screen, window, element)?.text?.trim().orEmpty()
            if (text.isEmpty()) return handOver
            val shown = Placeholders.forConfirmation(task.hide(text))
            return ask("Send to $title on $app: '$shown'?", shown, listOf(title))
        }
        if (category == Category.DELETING) {
            val title = window?.let { ScreenTitle.of(screen, it, label, withRule3 = false) }
                ?.takeIf { !sameName(it, label) }
                ?.let { Placeholders.forConfirmation(task.hide(it)) }
            val scope = DeleteScope.of(screen, pressed, window)
            if (scope is DeleteScope.Selection) return ask("Delete ${scope.count} ${if (scope.count == 1) "item" else "items"} in $app?", "${scope.count}", omits = true)
            val row = (scope as? DeleteScope.Row)?.let { rowShown(screen, it.row, task) }
            return when {
                row != null -> ask("Delete '$row' in $app?", row)
                title != null -> ask("Delete '$title' in $app?", title)
                else -> Decision.HandOver(
                    HandOver(HandOverKind.RECIPIENT, "I can't see what this deletes. Please check it and do it yourself, then say 'Kestrel, continue'."),
                )
            }
        }
        val target = name ?: proposal.pointText ?: "this"
        if (category == Category.ACCEPTING_TERMS) return ask("Accept the terms in $app with '$target'?", null)
        return ask("Tap '$target' in $app?", null)
    }

    /**
     * A link's question: "Open <host> in <app>? It sends what the link holds." The host comes from the link itself (for a
     * link without one, such as `mailto:`, "a mailto link"), the app from [Proposal.linkTargetPackage] with its label in
     * [Proposal.receivingAppLabel]; the content is the whole link, so that a changed link needs a new yes. Without a
     * resolved app or a readable link, it hands over.
     */
    private fun link(proposal: Proposal, prefix: String, category: Category): Decision {
        val link = proposal.link?.trim().orEmpty()
        val target = proposal.linkTargetPackage
        val place = linkPlace(link)
        if (target == null || place == null) return Decision.HandOver(HandOver(HandOverKind.RECIPIENT, LINK_UNKNOWN))
        val app = appName(proposal.receivingAppLabel, target)
        val body = "Open $place in $app? It sends what the link holds."
        return Decision.Confirm(Confirmation(prefix + body, spoken(prefix, body, null), category, listOf(place), app, link, null, null, omits = true))
    }

    /**
     * A fetch's question: "Fetch a page from <host>? It sends what the address holds." The card shows the whole address
     * below it, so a spoken yes never counts, and the content is the address, so that a changed one needs a new yes.
     */
    private fun fetch(proposal: Proposal, prefix: String, category: Category): Decision {
        val address = proposal.link?.trim().orEmpty()
        val host = linkPlace(address) ?: return Decision.HandOver(HandOver(HandOverKind.RECIPIENT, LINK_UNKNOWN))
        val spoken = "${prefix}Fetch a page from $host? It sends what the address holds."
        return Decision.Confirm(Confirmation("$spoken\n$address", spoken, category, listOf(host), null, address, null, null))
    }

    private fun moves(file: FileFacts?): String {
        if (file == null) return "Move a file?"
        val what = (if (file.isFolder) "the folder " else "") + "'${oneLine(file.name)}'"
        val name = "'${oneLine(file.toName)}'"
        return when {
            file.toFolder == file.folder -> "Rename $what in ${place(file.folder)} to $name?"
            file.toName == file.name -> "Move $what from ${place(file.folder)} to ${place(file.toFolder)}?"
            else -> "Move $what from ${place(file.folder)} to ${place(file.toFolder)} as $name?"
        }
    }

    private fun deletes(file: FileFacts?): String {
        if (file == null) return "Delete a file? It can't be undone."
        val what = if (file.isFolder) "the empty folder '${oneLine(file.name)}'" else "'${oneLine(file.name)}' (${ByteSize.text(file.size)})"
        return "Delete $what from ${place(file.folder)}? It can't be undone."
    }

    internal fun place(folder: String): String = oneLine(folder).ifEmpty { "the top folder" }

    // A file's name may hold a line break, which would look like a line of Kestrel's own.
    internal fun oneLine(name: String): String = name.replace(BREAKS, " ")

    /** An https link's host; for another scheme "a <scheme> link", because `whatsapp://send` names an action, not a host. */
    private fun linkPlace(link: String): String? {
        val uri = try {
            URI(link)
        } catch (e: URISyntaxException) {
            return null
        }
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme == "https") return uri.host?.takeIf { it.isNotEmpty() }?.lowercase()
        return "a $scheme link"
    }

    /**
     * Whom a send in a share flow goes to, as the screen shows it now, never the rows that the flow selected earlier
     * (review 2 C1 and I1): in a list of rows, the tapped row and every row with a checked element, each by its row's
     * name; in a chat (a window with a message field, empty or not), its title by the title's rules 1, 2 and 4, when it is
     * a row that the flow selected; in a dialog without rows or a message field (an app's own "Send to …?"), the selected
     * rows when the dialog shows each of their names as whole words outside every list of rows. Null when the screen does
     * not show whom it sends to, or a row has no name.
     */
    private fun flowRecipients(screen: ScreenSnapshot, pressed: Int?, window: WindowSummary, flow: ShareFlow, appLabel: String?): List<String>? {
        // Rows that the screen shows as tapped or checked name the recipients, also beside a comment field.
        val rows = (listOfNotNull(pressed?.let { ContextRules.row(screen, it) }) + ContextRules.checkedRows(screen, window.id)).distinct()
        if (rows.isNotEmpty()) return rows.map { ContextRules.rowName(screen, it) ?: return null }.distinct()
        // A chat counts by its message field, also an empty one, so that a chat is never read as a dialog (review 2-2 New 1).
        if (ContextRules.messageField(screen, window.id) == null) {
            return flow.selected.takeIf { selected -> selected.isNotEmpty() && selected.all { ContextRules.showsName(screen, window.id, it) } }
        }
        val title = ScreenTitle.of(screen, window, appLabel, withRule3 = false)
            ?.takeIf { !sameName(it, appLabel) } ?: return null
        return listOf(title).takeIf { flow.selected.any { sameName(it, title) } }
    }

    // Two names are the same name when they fold alike (spec 9.6), as every other comparison of the safety check reads
    // a screen's text: letter case, diacritics, punctuation and datamarking's mark aside.
    private fun sameName(name: String, other: String?): Boolean = other != null && Normalizer.normalize(name) == Normalizer.normalize(other)

    private fun folded(text: String?): String = text?.let(Normalizer::normalize).orEmpty()

    /** The app's launcher label, or the last part of its package. */
    fun appName(label: String?, packageName: String?): String =
        label?.takeIf { it.isNotBlank() } ?: packageName?.substringAfterLast('.') ?: "this app"

    /**
     * A row of a list as a delete's question names it: its name as the screen shows it, with the task's secrets hidden and
     * a placeholder named by its kind; null for a row without a name. A loop's question names its rows by the same rule.
     */
    fun rowShown(screen: ScreenSnapshot, row: Int, task: TaskSafety): String? =
        ContextRules.rowName(screen, row)?.let { Placeholders.forConfirmation(task.hide(it)) }

    /**
     * An e-mail's question: every address and name in the full texts and descriptions of To, Cc and Bcc, also text that
     * has not become a chip yet, read by [EmailRecipients]; the subject; the body; attachments or a forwarded message. Null
     * when a part of a recipient field cannot be read as an address.
     */
    private fun email(
        screen: ScreenSnapshot,
        window: WindowSummary,
        fields: List<Int>,
        targetKey: String?,
        targetBounds: IntRect?,
        prefix: String,
        category: Category,
        app: String,
        task: TaskSafety,
    ): Decision? {
        val to = mutableListOf<String>()
        val copies = mutableListOf<String>()
        for (field in fields) {
            val kind = RecipientField.of(screen.elements[field])
            val pieces = screen.elements.indices.filter { it == field || field in ScreenTree.ancestors(screen, it) }
                .flatMap { listOfNotNull(screen.elements[it].text, screen.elements[it].contentDescription) }
            for (part in pieces.flatMap { EmailRecipients.parts(it) ?: return null }) {
                if (part.addresses.isEmpty() && part.named) return null
                (if (kind?.isCopy == true) copies else to) += part.addresses
            }
        }
        val recipients = (to + copies).distinct()
        if (recipients.isEmpty()) return null
        val inWindow = screen.elements.filter { it.windowId == window.id }
        fun isSubject(it: ScreenElement) = "subject" in folded(ScreenTree.idName(it.viewId)) || folded(it.hint) == "subject"
        val subject = Placeholders.forConfirmation(task.hide(inWindow.firstOrNull { it.editable && isSubject(it) }?.text?.trim().orEmpty()))
        val body = task.hide(inWindow.firstOrNull { it.editable && !ContextRules.isRecipientField(it) && !isSubject(it) }?.text?.trim().orEmpty())
        val attachments = inWindow.count { "attachment" in folded(ScreenTree.idName(it.viewId)) }
        val forwarded = inWindow.any { "forwarded message" in folded(it.text) }
        val extra = when {
            forwarded -> " with the forwarded message"
            attachments > 0 -> " with $attachments ${if (attachments == 1) "attachment" else "attachments"}"
            else -> ""
        }
        val main = to.distinct().ifEmpty { copies.distinct() }
        val copyText = copies.distinct().filter { it !in main }.takeIf { it.isNotEmpty() }?.let { " and, as a copy, ${it.joinToString(" and ")}" }.orEmpty()
        val shown = Placeholders.forConfirmation(body)
        val sentence = "Send an e-mail to ${main.joinToString(" and ")}$copyText, subject '$subject'$extra: '$shown'?"
        return Decision.Confirm(
            Confirmation(prefix + sentence, spoken(prefix, sentence, shown), category, recipients, app, shown, targetKey, targetBounds, omits = extra.isNotEmpty()),
        )
    }

    /** The editable field beside the send button: the one nearest to the target in the same window. */
    private fun composeField(screen: ScreenSnapshot, window: WindowSummary, target: ScreenElement?): ScreenElement? {
        val fields = screen.elements.filter { it.windowId == window.id && it.editable && !it.password }
        if (target == null) return fields.singleOrNull()
        return fields.minByOrNull { kotlin.math.abs(it.bounds.centerY - target.bounds.centerY) }
    }

    private fun items(count: ShareCount?): String {
        count ?: return "the items"
        val parts = listOfNotNull(
            count.photos.takeIf { it > 0 }?.let { "$it ${if (it == 1) "photo" else "photos"}" },
            count.videos.takeIf { it > 0 }?.let { "$it ${if (it == 1) "video" else "videos"}" },
        )
        return parts.joinToString(" and ").ifEmpty { "the items" }
    }

    /** The spoken question: a content over 200 characters is cut at its last word before 200, with how much is left. */
    fun spoken(prefix: String, body: String, content: String?): String {
        if (content == null || content.length <= SPOKEN_LIMIT) return prefix + body
        val cut = content.substring(0, SPOKEN_LIMIT).substringBeforeLast(' ').ifEmpty { content.substring(0, SPOKEN_LIMIT) }
        val left = content.length - cut.length
        return prefix + body.replace(content, "$cut… and $left more characters")
    }
}
