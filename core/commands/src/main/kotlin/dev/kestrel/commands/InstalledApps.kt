package dev.kestrel.commands

import dev.kestrel.commands.text.LabelMatcher
import dev.kestrel.commands.text.MatchRules
import dev.kestrel.commands.text.NamePick
import dev.kestrel.commands.text.Normalizer
import dev.kestrel.commands.text.Pick

/** An app that the launcher shows: its [label], and whether it belongs to the work profile ([work]). */
interface InstalledApp {
    val label: String
    val work: Boolean
}

/**
 * Whether "open work X" can reach a work profile (design spec, Appendix A): one is [PRESENT]; one is there, but Android did
 * not list its apps, so they are unknown ([UNREADABLE]); there is none ([ABSENT]); or Android is older than 15, where
 * Kestrel cannot tell a work profile from Secure Folder or a clone profile ([UNSUPPORTED]).
 */
enum class WorkProfile { PRESENT, UNREADABLE, ABSENT, UNSUPPORTED }

/**
 * The apps that "open X" chooses from (design spec, section 9.5): the launcher's apps of the owner's profile and, while
 * [workProfile] is [WorkProfile.PRESENT], those of the work profile; while it is [WorkProfile.UNREADABLE], the work
 * profile's apps are unknown, never none. Its text form never shows a name, because the apps
 * say what the owner uses (section 13.5).
 */
data class InstalledApps<out A : InstalledApp>(val apps: List<A>, val workProfile: WorkProfile) {
    override fun toString() = "InstalledApps(${apps.size} apps, workProfile=$workProfile)"
}

/** What "open X" found among the installed apps. */
sealed interface AppFind<out A> {
    data class One<A>(val app: A) : AppFind<A>

    /** Close names, for "Which one?". */
    data class Several<A>(val apps: List<A>) : AppFind<A>

    /** "Open work X" names an app of the owner's, and [workProfile] says why no work profile can open it. */
    data class NoWorkProfile(val workProfile: WorkProfile) : AppFind<Nothing>

    /** X names no installed app, or an app and a task. */
    data object None : AppFind<Nothing>

    /** X names no app that Kestrel knows, and it may name one of the work profile's apps, which are unknown. */
    data object Unknown : AppFind<Nothing>
}

/**
 * The one rule by which "open X" names an app (design spec, section 9.5, and Appendix A): the routing reads it to decide
 * whether the phrase is an instant command at all ([InstantRouting]), and the command reads it again to choose the app.
 * "Open X" looks among all the apps, where an app of the owner's stands for the same app in the work profile; "open work
 * X" among the work profile's apps, or, without a work profile that Kestrel can use, among the owner's apps, so that the
 * command can say why it cannot open the work app. Polite words and "app" at the end of X are no part of the name. When
 * X's leading words are exactly an app's name and more words follow, as in "Gmail and reply", X is an app and a task,
 * not a name, so it finds none; unless X's words, as many as a longer app's name has, match that longer name, as "Google
 * Map" matches "Google Maps" after "Google" ("Google and search" does not). Otherwise the matcher decides, so that a near
 * miss of the recogniser still finds the app or asks "Which one?"; with [find]'s `exact`, as while dictating, only an
 * app whose name has exactly X's words, without leading articles, counts ("G mail" is then not Gmail).
 */
object OpenApps {
    private val ARTICLES = setOf("the", "a", "an")

    // Words after an app's name that add no task: "open Camera now", "open the Clock app".
    private val NO_TASK = CommandParser.POLITE_WORDS + setOf("app", "application")

    fun <A : InstalledApp> find(command: PhoneCommand.OpenApp, installed: InstalledApps<A>, exact: Boolean = false): AppFind<A> {
        val reachable = reachable(command, installed)
        val among = among(command, installed)
        val name = withoutEnding(command.name)
        if (unknownWork(command, installed)) return AppFind.Unknown
        // "Open X" that names none of the owner's apps may name one of the work profile's, which are unknown.
        val unknown = installed.workProfile == WorkProfile.UNREADABLE
        val apps = if (exact) among.filter { sameWords(name, it.label) } else among
        if (appAndTask(name, apps)) return AppFind.None
        return when (val picked = NamePick.pick(name, apps, { it.label }, { !it.work })) {
            Pick.None -> if (unknown) AppFind.Unknown else AppFind.None
            is Pick.One -> if (reachable) AppFind.One(picked.item) else AppFind.NoWorkProfile(installed.workProfile)
            is Pick.Several -> if (reachable) AppFind.Several(picked.items) else AppFind.NoWorkProfile(installed.workProfile)
        }
    }

    /**
     * Whether X's leading words are exactly the name of an app among those that [find] looks in and more words follow, so
     * that X is an app and a task (design spec, sections 9.5 and 22.7.2), by the rule by which [find] finds none for it.
     * "Open work X" while the work profile's apps are unknown is never one, because [find] finds [AppFind.Unknown] for it.
     */
    fun <A : InstalledApp> namesAnAppAndATask(command: PhoneCommand.OpenApp, installed: InstalledApps<A>): Boolean =
        !unknownWork(command, installed) && appAndTask(withoutEnding(command.name), among(command, installed))

    /** How many words X has once polite words and "app" at its end are dropped, as [find] drops them (section 22.7.2). */
    fun nameWords(command: PhoneCommand.OpenApp): Int = Normalizer.words(withoutEnding(command.name)).size

    // "Open work X" while the work profile's apps are unknown: X may name any of them.
    private fun unknownWork(command: PhoneCommand.OpenApp, installed: InstalledApps<*>): Boolean =
        command.work && installed.workProfile == WorkProfile.UNREADABLE

    private fun reachable(command: PhoneCommand.OpenApp, installed: InstalledApps<*>): Boolean =
        !command.work || installed.workProfile == WorkProfile.PRESENT

    // "Open X" looks among all the apps; "open work X" among the work profile's, or, without one that Kestrel can use,
    // among the owner's, so that the command can say why it cannot open the work app.
    private fun <A : InstalledApp> among(command: PhoneCommand.OpenApp, installed: InstalledApps<A>): List<A> = when {
        !command.work -> installed.apps
        reachable(command, installed) -> installed.apps.filter { it.work }
        else -> installed.apps.filter { !it.work }
    }

    private fun withoutEnding(name: String): String {
        val words = Normalizer.words(name)
        var end = words.size
        while (end > 1 && words[end - 1] in NO_TASK) end--
        return if (end == words.size) name else cutWords(name, 0, end)
    }

    // The longest run of leading words that is exactly an app's name decides; the whole name never counts as a task.
    private fun appAndTask(name: String, apps: List<InstalledApp>): Boolean {
        if (apps.any { LabelMatcher.exact(name, it.label) }) return false
        val words = Normalizer.words(name)
        val articles = words.takeWhile { it in ARTICLES }.size
        for (end in words.size - 1 downTo 1) {
            val leading = cutWords(name, 0, end)
            if (apps.none { LabelMatcher.exact(leading, it.label) }) continue
            val start = withoutArticles(words.subList(0, end))
            return apps.none { app -> continues(name, words.size, articles, start, app.label) }
        }
        return false
    }

    // Whether [label] is a longer name that starts with the words [start] and the said words, as many as it has, match it.
    private fun continues(name: String, said: Int, articles: Int, start: List<String>, label: String): Boolean {
        val named = withoutArticles(Normalizer.words(label))
        if (named.size <= start.size || named.subList(0, start.size) != start) return false
        val words = minOf(said, articles + named.size)
        return LabelMatcher.score(cutWords(name, 0, words), label) >= MatchRules.ACCEPT
    }

    // The same words after normalising and without leading articles: "the Gmail" is Gmail, "G mail" is not.
    private fun sameWords(name: String, label: String): Boolean =
        withoutArticles(Normalizer.words(name)) == withoutArticles(Normalizer.words(label))

    private fun withoutArticles(words: List<String>): List<String> = words.dropWhile { it in ARTICLES }.ifEmpty { words }
}
