package dev.kestrel.safety

import dev.kestrel.commands.text.Normalizer
import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.URISyntaxException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException

/** What [LinkCheck] says about a link: it may open with at least [Allowed.category], or it is refused with a sentence. */
sealed interface LinkVerdict {
    data class Allowed(val category: Category) : LinkVerdict

    /**
     * [rule] is [SafetyRule.LINK] for the link's own form, or the rule of the app that it opens, then [app], the package of
     * that app (plan 8I's fix round), which the evaluation's record of the step names.
     */
    data class Refused(val reason: String, val rule: SafetyRule = SafetyRule.LINK, val app: String? = null) : LinkVerdict {
        override fun toString(): String = "Refused(reasonLength=${reason.length}, rule=$rule, app=${app != null})"
    }
}

/**
 * Checks every link before Kestrel opens it (design D11 and D32 item 12 of sub-project 5): `open_url` opens only `https`,
 * `open_deep_link` only spec 11.4's schemes, never `intent:`, `file:`, `content:`, `javascript:` or `android-app:`, and
 * never a link whose activity belongs to Kestrel, an agent-free app or Play services. A `tel:` link opens only in a phone
 * app of `phonePackages`, only the dial screen, and only for a number that Kestrel may dial ([EmergencyGuard.telAllowed]).
 * A link that the owner did not name himself (see [fromOwner]) and that carries a query or a fragment with data ("=", "&"
 * or a digit; a section anchor is none) sends that data off the phone, so it is `SENDING` (research r52, fixture 12;
 * review 2 M5 and 2-2 New 5), unless it is a `geo:` or an https search whose query values are only the task's known words
 * (fix-6b item 10, review 6b-links I1 and M1). Data in a link's path is not recognised; spec 12.1 names that gap.
 *
 * What Kestrel sends to the web itself, without showing it, has rules of its own (spec 12.1, D55): [fetch] judges the
 * address of `web_fetch`, where that gap does not exist, and [search] the words of `web_search`.
 */
object LinkCheck {
    val DEEP_LINK_SCHEMES: Set<String> = setOf("viber", "whatsapp", "tg", "waze", "google.navigation", "geo", "tel", "sms", "mailto")
    private val NEVER = setOf("intent", "file", "content", "javascript", "android-app")
    private val SCHEME = Regex("^([a-zA-Z][a-zA-Z0-9+.-]*):")
    private const val PLAY_SERVICES = "com.google.android.gms"
    private const val KESTREL = "dev.kestrel"
    private const val HTTPS_ONLY = "Only https links."
    private const val UNREADABLE = "The link cannot be read."
    private const val PLACEHOLDER = "Kestrel never sends a placeholder's value to the web."
    private val LONG_NUMBER = Regex("[0-9]{6,}")

    /** The hosts whose links can send a message by themselves, with every host below them. */
    private val MESSENGER_HOSTS = setOf(
        "t.me", "telegram.me", "telegram.dog", "telegram.org", "wa.me", "whatsapp.com", "whatsapp.net", "viber.com", "viber.me", "vb.me",
    )

    /** The parameter names of a search, by scheme (spec 12.1): a link with any other parameter name keeps its data rule. */
    val SEARCH_KEYS: Map<String, Set<String>> = mapOf(
        "geo" to setOf("q"),
        "https" to setOf("q", "query", "search_query", "search", "text"),
    )

    /** The messengers' apps: a link that one of them opens can send by itself, whatever its host. */
    private val MESSENGER_PACKAGES = setOf(SelfChats.TELEGRAM, SelfChats.TELEGRAM_WEB, SelfChats.WHATSAPP, "com.whatsapp.w4b", SelfChats.VIBER)

    /** Checks [link], which a tool opens as an action of [kind], with the [task]'s own words, in the app [targetPackage]. */
    fun check(
        link: String,
        kind: ActionKind,
        task: TaskSafety,
        targetPackage: String?,
        isAgentFree: (String?) -> Boolean,
        emergency: EmergencyNumbers,
        phonePackages: Set<String> = EmergencyGuard.PHONE_PACKAGES,
    ): LinkVerdict {
        val text = link.trim()
        val scheme = SCHEME.find(text)?.groupValues?.get(1)?.lowercase() ?: return LinkVerdict.Refused("The link has no scheme.")
        if (scheme in NEVER) return LinkVerdict.Refused("Kestrel never opens $scheme links.")
        when (kind) {
            ActionKind.OPEN_URL -> if (scheme != "https") return LinkVerdict.Refused(HTTPS_ONLY)
            ActionKind.OPEN_DEEP_LINK -> if (scheme !in DEEP_LINK_SCHEMES) return LinkVerdict.Refused("Kestrel opens no $scheme links.")
            else -> return LinkVerdict.Refused("Only open_url and open_deep_link open links.")
        }
        if (scheme == "https") {
            if (hostOf(text).isNullOrEmpty()) return LinkVerdict.Refused(UNREADABLE)
        }
        if (targetPackage == KESTREL || targetPackage == PLAY_SERVICES || (targetPackage != null && isAgentFree(targetPackage))) {
            return LinkVerdict.Refused("The link opens an app that the agent may not use.", SafetyRule.closedApp(targetPackage), targetPackage)
        }
        if (scheme == "tel") {
            if (targetPackage != null && targetPackage !in phonePackages) return LinkVerdict.Refused("Kestrel opens a tel: link only in the phone app.")
            val number = text.substringAfter(':').substringBefore('?')
            if (!EmergencyGuard.telAllowed(number, emergency)) return LinkVerdict.Refused("Kestrel doesn't open this number; dial it yourself.")
        }
        // Data in the query or the fragment of a link that the screen or a data tool gave leaves the phone with it. A
        // fragment counts only when it holds "=", "&" or a digit, because a section anchor ("#History") is a word.
        val data = text.substringAfter('?', "").substringBefore('#').isNotEmpty() || fragmentHoldsData(text)
        val reads = !data || fromOwner(text, task.owner) || searchesKnownWords(text, scheme, targetPackage, task.knownWords)
        return LinkVerdict.Allowed(if (reads) Category.READING else Category.SENDING)
    }

    /**
     * Checks the [address] of a page that Kestrel fetches without showing it (spec 12.1, D55). It reads only when the web
     * gave the address in this task ([fromWebResult]), which can hold only what an earlier request of the task sent, or when
     * the owner named its site ([fromOwner]). Every other address sends, whatever it holds, because the model wrote it and
     * a text of the phone can stand in its host, its path, its query or its fragment in any encoding.
     */
    fun fetch(address: String, fromWebResult: Boolean, task: TaskSafety): LinkVerdict {
        val text = address.trim()
        if (!SCHEME.find(text)?.groupValues?.get(1).equals("https", ignoreCase = true)) return LinkVerdict.Refused(HTTPS_ONLY)
        if (Placeholders.holdsOne(decode(text, plusIsSpace = false) ?: text)) return LinkVerdict.Refused(PLACEHOLDER)
        if (hostOf(text).isNullOrEmpty()) return LinkVerdict.Refused(UNREADABLE)
        if (URI(text).rawUserInfo != null) return LinkVerdict.Refused("Kestrel sends no sign-in with an address.")
        return LinkVerdict.Allowed(if (fromWebResult || fromOwner(text, task.owner)) Category.READING else Category.SENDING)
    }

    /**
     * Checks the words of a web search (spec 12.1, D55), which go only to Kestrel's one search service, never to a host that a page chose, so they read,
     * unless they hold an e-mail address or a run of 6 or more digits that he did not say himself.
     */
    fun search(query: String, task: TaskSafety): LinkVerdict {
        if (Placeholders.holdsOne(query)) return LinkVerdict.Refused(PLACEHOLDER)
        val plain = Normalizer.plain(query).text
        val his = EmailRecipients.EMAIL.findAll(plain).all { task.owner.names(it.value) } &&
            LONG_NUMBER.findAll(plain).all { number -> task.owner.digits.any { number.value in it } }
        return LinkVerdict.Allowed(if (his) Category.READING else Category.SENDING)
    }

    /**
     * Whether the owner named [link] himself (D32 item 12; spec 12.3), in his own words, which never hold a text of the
     * screen, a data tool or the model: an https link by its host's labels ([OwnerText.namesHost]), the host that `URI`
     * reads after any userinfo; any other link as a whole ([OwnerText.names]), because in `whatsapp://send?…`,
     * `viber://forward?…` or `tg://share?…` the "host" is an action word that most messaging requests hold (D12).
     */
    internal fun fromOwner(link: String, owner: OwnerText): Boolean {
        val text = link.trim()
        val https = SCHEME.find(text)?.groupValues?.get(1).equals("https", ignoreCase = true)
        val host = if (https) hostOf(text) else null
        return if (host != null) owner.namesHost(host) else owner.names(text)
    }

    /**
     * A `geo:` or https link that no messenger opens, whose every parameter is one of [SEARCH_KEYS] and whose every value,
     * decoded, holds only letters that the fold keeps, ASCII digits and spaces, and folds to [known] alone (the owner's
     * words and the memory values that the task used): it types his request into a search, so it reads. A messenger's host
     * (letter case and a trailing dot aside) or app, another name, a parameter without a value, any other character (a sign,
     * a mark, a superscript or a letter outside the Basic Multilingual Plane, which the fold would drop), a fragment with
     * data, a placeholder or a value that cannot be decoded keeps the link's data rule.
     */
    private fun searchesKnownWords(text: String, scheme: String, targetPackage: String?, known: Set<String>): Boolean {
        val keys = SEARCH_KEYS[scheme] ?: return false
        if (targetPackage in MESSENGER_PACKAGES) return false
        if (scheme == "https") {
            val host = hostOf(text)?.lowercase()?.trimEnd('.') ?: return false
            if (MESSENGER_HOSTS.any { host == it || host.endsWith(".$it") }) return false
        }
        if (fragmentHoldsData(text)) return false
        val query = text.substringAfter('?', "").substringBefore('#')
        if (query.isEmpty()) return false
        return query.split('&').all { parameter ->
            val name = parameter.substringBefore('=', "")
            val value = decode(parameter.substringAfter('=', ""), plusIsSpace = true)
            val words = value?.let(Normalizer::words).orEmpty()
            name in keys && value != null && searchable(value) && !Placeholders.holdsOne(value) && words.isNotEmpty() && words.all { it in known }
        }
    }

    // Only characters that the fold keeps as they are or as plain letters: the words that it compares are then all that
    // the value holds, apart from letter case, diacritics and the script of a letter.
    private fun searchable(value: String): Boolean = java.text.Normalizer.normalize(value, java.text.Normalizer.Form.NFC).all {
        it == ' ' || it in '0'..'9' || (it.isLetter() && Normalizer.normalize(it.toString()).isNotEmpty())
    }

    private fun fragmentHoldsData(text: String): Boolean = text.substringAfter('#', "").any { it == '=' || it == '&' || it.isDigit() }

    private fun hostOf(text: String): String? = try {
        URI(text).host
    } catch (e: URISyntaxException) {
        null
    }

    /**
     * [text] with its percent escapes decoded as UTF-8, and "+" as a space when [plusIsSpace] (a web form's query); null when
     * an escape or its bytes cannot be read.
     */
    fun decode(text: String, plusIsSpace: Boolean): String? {
        val bytes = ByteArrayOutputStream()
        var index = 0
        while (index < text.length) {
            val char = text[index]
            if (char == '%') {
                val hex = text.substring(index + 1, minOf(index + 3, text.length))
                if (hex.length != 2 || !hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return null
                bytes.write(hex.toInt(16))
                index += 3
                continue
            }
            val point = text.codePointAt(index)
            val piece = if (char == '+' && plusIsSpace) " " else String(Character.toChars(point))
            bytes.write(piece.toByteArray(Charsets.UTF_8))
            index += Character.charCount(point)
        }
        return try {
            Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes.toByteArray())).toString()
        } catch (e: CharacterCodingException) {
            null
        }
    }
}
