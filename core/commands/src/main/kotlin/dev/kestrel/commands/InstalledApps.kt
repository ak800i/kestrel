package dev.kestrel.commands

import dev.kestrel.commands.text.NamePick
import dev.kestrel.commands.text.Pick

/** An app that the launcher shows: its [label], and whether it belongs to the work profile ([work]). */
interface InstalledApp {
    val label: String
    val work: Boolean
}

/**
 * Whether "open work X" can reach a work profile (design spec, Appendix A): one is [PRESENT]; there is none ([ABSENT]); or
 * Android is older than 15, where Kestrel cannot tell a work profile from Secure Folder or a clone profile
 * ([UNSUPPORTED]).
 */
enum class WorkProfile { PRESENT, ABSENT, UNSUPPORTED }

/**
 * The apps that "open X" chooses from (design spec, section 9.5): the launcher's apps of the owner's profile and, while
 * [workProfile] is [WorkProfile.PRESENT], those of the work profile. Its text form never shows a name, because the apps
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

    /** X names no installed app. */
    data object None : AppFind<Nothing>
}

/**
 * The one rule by which "open X" names an app (design spec, section 9.5, and Appendix A): the routing reads it to decide
 * whether the phrase is an instant command at all ([InstantRouting]), and the command reads it again to choose the app.
 * "Open X" looks among all the apps, where an app of the owner's stands for the same app in the work profile; "open work
 * X" among the work profile's apps, or, without a work profile that Kestrel can use, among the owner's apps, so that the
 * command can say why it cannot open the work app.
 */
object OpenApps {
    fun <A : InstalledApp> find(command: PhoneCommand.OpenApp, installed: InstalledApps<A>): AppFind<A> {
        val reachable = !command.work || installed.workProfile == WorkProfile.PRESENT
        val apps = when {
            !command.work -> installed.apps
            reachable -> installed.apps.filter { it.work }
            else -> installed.apps.filter { !it.work }
        }
        return when (val picked = NamePick.pick(command.name, apps, { it.label }, { !it.work })) {
            Pick.None -> AppFind.None
            is Pick.One -> if (reachable) AppFind.One(picked.item) else AppFind.NoWorkProfile(installed.workProfile)
            is Pick.Several -> if (reachable) AppFind.Several(picked.items) else AppFind.NoWorkProfile(installed.workProfile)
        }
    }
}
