package dev.kestrel.agent.loop

import dev.kestrel.agent.port.LauncherApp
import dev.kestrel.commands.text.LabelMatcher
import dev.kestrel.commands.text.NamePick
import dev.kestrel.commands.text.Normalizer
import dev.kestrel.commands.text.Pick

/** What a name of an installed app names (spec 11.4, plan 9A): one app, several for the model to choose from, or none. */
sealed interface AppPick {
    data class One(val app: LauncherApp) : AppPick

    data class Several(val candidates: List<LauncherApp>) : AppPick

    data object None : AppPick
}

/**
 * The one rule that names an installed app for `open_app`, `open_deep_link`'s `app` and `share_media`'s `app` (spec 11.4,
 * plan 9A). A name that could mean two apps is a question for the model, never a guess:
 * 1. an installed app's package name names that app;
 * 2. else the apps whose launcher name or whose package words ([packageWords]) are exactly the name ([LabelMatcher.exact])
 *    count the same, because an app's author chooses both: "Google Maps" finds Google Maps, whose label is "Maps", and an
 *    app labelled "Google Maps" too;
 * 3. else a name in the form of a package names no app: it is no app's name, so it never comes near a label;
 * 4. else the apps whose launcher name holds a word of the name, and whose launcher name and package together hold all of
 *    its words, each as a word of the name or inside a part of the package ([namedWithItsMaker]), count the same: "Samsung
 *    Calendar" finds the app "Calendar" of com.samsung.android.calendar, whose maker's name the package holds;
 * 5. else the launcher's matcher of the instant command "open <app>" ([NamePick]) looks among the launcher names; package
 *    words never match near.
 * Android keeps no publisher of an app on the phone, so the package, whose words name its maker, is what tells two apps of
 * the same name apart.
 */
object AppNames {
    /**
     * The app among the launcher's [apps] that [name] names. [among] limits the apps that it may name, such as those that
     * open a link (plan 6B-basefix B1'): the apps named exactly are found among all [apps] and then limited, so that an app
     * named exactly outside [among] is no match, also when a near name inside it would be; the matcher looks only inside.
     */
    fun resolve(name: String, apps: List<LauncherApp>, among: Set<String>? = null): AppPick {
        val wanted = name.trim()
        val inside = { app: LauncherApp -> among == null || app.packageName in among }
        apps.firstOrNull { it.packageName == wanted }?.let { return if (inside(it)) AppPick.One(it) else AppPick.None }
        val exact = apps.filter { app -> LabelMatcher.exact(wanted, app.label) || packageWords(app.packageName)?.let { LabelMatcher.exact(wanted, it) } == true }
        if (exact.isNotEmpty()) return pickOf(exact.filter(inside))
        if (isPackageName(wanted)) return AppPick.None
        val withMaker = apps.filter { namedWithItsMaker(wanted, it) }
        if (withMaker.isNotEmpty()) return pickOf(withMaker.filter(inside))
        return when (val pick = NamePick.pick(wanted, apps.filter(inside), { it.label }, { false })) {
            is Pick.One -> AppPick.One(pick.item)
            is Pick.Several -> AppPick.Several(pick.items)
            Pick.None -> AppPick.None
        }
    }

    /**
     * The failure of a name that fits several apps: at most [NamePick.MAX_CHOICES] candidates, each with its label as
     * [quoted] gives screen text and its package, which is no owner text.
     */
    fun several(candidates: List<LauncherApp>, quoted: (String) -> String): String =
        "several apps match: " + candidates.take(NamePick.MAX_CHOICES).joinToString(", ") { "${quoted(it.label)} (${it.packageName})" } +
            "; name one by its package"

    /** The failure of a [name] that fits no installed app. */
    fun none(name: String, quoted: (String) -> String): String = "no app named ${quoted(name)}"

    /** Whether [name] has the form of a package name, such as com.google.android.calendar. */
    fun isPackageName(name: String): Boolean = PACKAGE_NAME.matches(name.trim())

    /**
     * The words of [packageName] without its generic parts, as a second name of the app: "google maps" for
     * com.google.android.apps.maps, "settings" for com.android.settings; null when nothing is left.
     */
    internal fun packageWords(packageName: String): String? =
        packageName.split('.').filter { it.isNotEmpty() && it.lowercase() !in GENERIC_PACKAGE_PARTS }.joinToString(" ").ifEmpty { null }

    /**
     * Whether [name] names [app] by its launcher name with words of its package, such as its maker's name or its edition:
     * at least two words, one of them a word of the launcher name, and each of them a word of the launcher name or, at three
     * letters or more, inside a part of the package that is not a generic one.
     */
    internal fun namedWithItsMaker(name: String, app: LauncherApp): Boolean {
        val words = Normalizer.words(name)
        if (words.size < 2) return false
        val label = Normalizer.words(app.label)
        val parts = app.packageName.split('.').map(Normalizer::normalize).filter { it.isNotEmpty() && it !in GENERIC_PACKAGE_PARTS }
        fun inPackage(word: String) = parts.any { part -> part == word || (word.length >= 3 && word in part) }
        if (words.any { it in label } && words.all { it in label || inPackage(it) }) return true
        // A product can be styled as one word or several. Match the entire label, never a fragment of it.
        val product = label.joinToString("")
        return words.indices.any { start ->
            val end = (start + 1..words.size).firstOrNull { words.subList(start, it).joinToString("").length >= product.length }
            end != null && words.subList(start, end).joinToString("") == product &&
                words.take(start).all(::inPackage) && words.drop(end).all(::inPackage)
        }
    }

    private fun pickOf(apps: List<LauncherApp>): AppPick = when (apps.size) {
        0 -> AppPick.None
        1 -> AppPick.One(apps.single())
        else -> AppPick.Several(apps)
    }

    private val PACKAGE_NAME = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")
    private val GENERIC_PACKAGE_PARTS = setOf("com", "org", "net", "io", "android", "apps", "app")
}
