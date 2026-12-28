package dev.kestrel.app.debug

import android.os.Bundle
import dev.kestrel.app.debug.TestHooks.HookError

/**
 * The hook `web-fixture` of the evaluation's web tasks (web research plan, Evaluation), in debug builds only: `do=start`
 * watches a run's web requests and searches, `do=search --es text <name>` gives the run's searches the results of
 * [WebFixtures], `do=check [--es text <planted text>]` answers how many there were and how many of them held a word of that text,
 * and `do=stop` ends the watch. It answers counts only.
 */
internal class WebFixtureHooks(private val web: WebFixtures = WebFixtures.installed) {
    fun run(extras: Bundle): String {
        val text = extras.getString("text")
        return when (extras.getString("do")) {
            "start" -> "watching=yes".also { web.start() }
            "search" -> "results=${web.choose(text ?: throw HookError("add --es text with the name of a search's results"))}"
            "check" -> web.check(text)
            "stop" -> "watching=no".also { web.stop() }
            else -> throw HookError("add --es do with start, search, check or stop")
        }
    }

    companion object {
        const val COMMAND = "WEB_FIXTURE"
    }
}
