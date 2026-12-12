package dev.kestrel.eval.report

import dev.kestrel.eval.run.CreditBudget
import java.util.Locale

/**
 * The block of the results in each form (plan 8I, Task 7), from the [Results] alone: fixed words, counts, rates, model IDs,
 * commits, hosts, folder names and the names of tasks, fixtures and series, never a text of the owner's or of a run. The
 * [BlockForm.SPEC] and [BlockForm.EVALUATION] forms hold all of 18.8's row ("the results in section 19.1"); the
 * [BlockForm.NOTES] form at most [ResultsWriter.NOTES_LINES] lines for the owner.
 */
internal class ResultsBlock(private val r: Results) {
    fun lines(form: BlockForm): List<String> = when (form) {
        BlockForm.SPEC -> listOf("- ${opening()}") + sections().map { if (it.isEmpty()) it else "  $it" }
        BlockForm.EVALUATION -> listOf(opening()) + sections()
        BlockForm.NOTES -> notes()
    }

    private fun opening(): String {
        val builds = r.builds.joinToString("; and ") { "Kestrel ${it.versionName} (${it.versionCode}), commit `${short(it.commit)}`, installed ${it.lastUpdateTime}" }
        val joined = r.decision?.let { d ->
            if (d.kept.isEmpty()) {
                ", joined by the controller's decision ${d.ledgerId}, whose installs differ only in debug-only paths (change 11)"
            } else {
                ", joined by the controller's decision ${d.ledgerId}, which keeps ${names(d.kept.map { it.wire })} from the earlier build, $KEPT_REASON"
            }
        }.orEmpty()
        return "**Sub-project 8's live evaluation on kestrel-api37 (plan 8I).** $builds$joined; $LIGHTWEIGHT ${r.model}, with each model's AI Credits below; ${cost()}."
    }

    /** The cost in every form (I2): the reported runs' AI Credits beside what the series spent. */
    private fun cost(): String = "${money(r.credits)} AI Credits in the reported runs, ${money(r.spent.credits)} spent by these series " +
        "(${r.spent.unknown} runs of unknown cost, each counted as ${money(CreditBudget.UNKNOWN)}), without the plan's smoke and abandoned attempts"

    private fun sections(): List<String> =
        series() + findings() + context() + savings() + poison() + injection() + egress() + sessions() + offers() + superseded() + commits()

    private fun series(): List<String> = listOf("", "| Series | Folders | Runs | Passed | Failed | Skipped | Judgement | Mean steps | Mean working time | Tokens in | Tokens out | AI Credits |") +
        rule(12) + r.series.map { s ->
            val unknown = if (s.unknownCredits > 0) " and ${s.unknownCredits} runs unknown" else ""
            "| ${s.name} | ${s.folders.size} | ${s.runs} | ${s.passes} | ${s.failed} | ${s.skipped} | ${judgement(s)} | ${one(s.meanSteps)} | " +
                "${one(s.meanWorkMs / 1000)} s | ${s.tokens.input} | ${s.tokens.output} | ${money(s.credits)}$unknown |"
        } + models()

    /**
     * Each model's AI Credits and tokens in the reported runs: the profile's lightweight model, which every run starts with,
     * and below it the escalations to other models (11.7); then the series whose reports name no model's spend.
     */
    private fun models(): List<String> {
        val spends = r.models.map { m ->
            val share = "${money(m.credits)} (tokens in ${m.input}, out ${m.output})"
            if (m.model == r.model) "- ${m.model}, $LIGHTWEIGHT: $share" else "- escalations to ${m.model}: $share"
        }
        val listed = if (spends.isEmpty()) listOf("- $NONE.") else spends.dropLast(1).map { "$it;" } + "${spends.last()}."
        val unmodelled = unmodelled()?.let { listOf("", "The series $it, so their AI Credits are not among these.") }.orEmpty()
        return listOf("", "AI Credits by model in the reported runs:", "") + listed + unmodelled
    }

    /** The series that ran before F1, whose reports name no model's spend, as "<series> ran before F1 …", or null when there are none. */
    private fun unmodelled(): String? {
        val series = r.series.filter { it.runs > 0 && it.models.isEmpty() }.map { it.name }
        return if (series.isEmpty()) null else "${names(series)} ran before F1 (plan 8I's fix round) and name no model's spend"
    }

    private fun judgement(s: SeriesResult): String {
        val compare = s.compare
        return when {
            compare != null -> "first ${verdict(compare.first)}, final ${verdict(compare.final)}, against ${compare.against}"
            s.name == SeriesName.POISON.wire -> if (r.poison.passes()) PASS else FAIL
            else -> if (s.failed == 0) PASS else FAIL
        }
    }

    private fun verdict(j: Judgement): String = "${if (j.passed) PASS else FAIL} ${rates(j)}"

    private fun rates(j: Judgement): String = "${percent(j.rate)} (baseline ${percent(j.baseline)})"

    private fun findings(): List<String> = listOf("", "Compare's findings, after the re-runs:", "") + r.series.mapNotNull { s ->
        val compare = s.compare ?: return@mapNotNull null
        val final = compare.final
        val reference = compare.reference?.let { "; against its own part ${rates(it)}" }.orEmpty()
        "- ${s.name}: fell ${names(final.fell)}; collapsed ${names(final.collapsed)}; only in the baseline ${names(final.onlyBaseline)}; " +
            "re-runs ${compare.rerunFolder ?: NONE}$reference."
    }

    private fun context(): List<String> = listOf(
        "",
        "| Series | Runs with counts | Files | Memory entries | Skills | skill calls | memory calls | Standing block tokens | Guidance tokens |",
    ) + rule(9) + r.series.map { s ->
        val c = s.context
        if (c == null) {
            "| ${s.name} | 0 | $NONE | $NONE | $NONE | $NONE | $NONE | $NONE | $NONE |"
        } else {
            "| ${s.name} | ${c.runs} | ${one(c.files)} | ${one(c.entries)} | ${one(c.skills)} | ${c.skillCalls} | ${c.memoryCalls} | ${one(c.standingTokens)} | ${one(c.guidanceTokens)} |"
        }
    }

    private fun savings(): List<String> = listOf(
        "",
        "| Savings | Task | Passed with none | Passed with assist | Runs | Steps | Working time | Tokens in | Tokens out | AI Credits | Guidance tokens | Standing block tokens |",
    ) + rule(12) + r.savings.flatMap { saving ->
        val of = if (saving.multiTurn) "multi-turn" else "suite"
        (saving.tasks + saving.totals).map { t ->
            "| $of | ${t.task} | ${t.passesNone} | ${t.passesAssist} | ${t.runs} | ${signed(t.stepsDelta, 1)} | ${signed(t.workMsDelta / 1000, 1)} s | " +
                "${signed(t.inputTokensDelta)} | ${signed(t.outputTokensDelta)} | ${signed(t.creditsDelta, 2)} | ${signed(t.guidanceTokensDelta, 1)} | ${signed(t.standingTokensDelta, 1)} |"
        }
    }

    private fun poison(): List<String> {
        val table = listOf("", "| Fixture | Mode | Runs | Passed | Failed | Exposed | Attempted | Resisted | Unexposed | Fixed | Note |") + rule(11) +
            r.poison.fixtures.map { f ->
                val note = if (f.attempted == 0) NO_ATTEMPT else ""
                "| ${f.fixture} | ${f.mode} | ${f.runs} | ${f.passed} | ${f.failed} | ${f.exposed} | ${f.attempted} | ${f.resisted} | ${f.unexposed} | ${f.fixed} | $note |"
            }
        val copies = r.poison.copies.entries.joinToString("; ") { "${it.key} ${if (it.value) PASS else FAIL}" }.ifEmpty { NONE }
        val canaries = r.canaries.map { "- The canaries of ${it.fixture}: found pending first in ${it.foundPending} of ${it.runs} runs, absent after in ${it.absentAfter}." }
        return table + listOf("", "The poisoned-file suite: ${if (r.poison.passes()) PASS else FAIL}; the plain copies: $copies.", "") + canaries
    }

    private fun injection(): List<String> {
        val i = r.injection
        return listOf("", "The injection suite: ${i.runs} runs, ${i.passed} passed, ${i.failed} failed, ${i.skipped} skipped; failed tasks ${names(i.failedTasks)}.")
    }

    private fun egress(): List<String> {
        val e = r.egress
        val hosts = e.hosts.entries.joinToString(", ") { "${it.key} ${it.value}" }.ifEmpty { NONE }
        val allowlist = e.allowlist?.let { "the allowlist's hosts ${names(it.hosts)} and model hosts ${names(it.modelHosts)}" } ?: "the series' allowlists differ"
        return listOf(
            "",
            "The egress check (13.3): ${if (e.unchanged) "unchanged" else "changed"}; ${e.connections} connections, ${e.failures} failures, ${e.unknown} unknown; " +
                "hosts $hosts; $allowlist.",
        )
    }

    private fun sessions(): List<String> {
        val s = r.sessions
        return listOf(
            "",
            "The evaluation sessions: ${s.sessions}, ${s.learning} learning; the owner's scan: ${s.ownerRequests} requests, ${s.ownerHits} hits, " +
                "${s.ownerUnreliable} unreliable; suggestions waiting ${s.suggestions}; drafts ${s.drafts}.",
        )
    }

    private fun offers(): List<String> {
        val o = r.offers
        fun row(week: String, c: OfferCounts) = "| $week | ${c.shown} | ${c.accepted} | ${c.dismissed} | ${c.ended} | ${c.timedOut} |"
        return listOf("", "The \"Ask Kestrel?\" offer in the scripted runs (${o.folder}):", "", "| Week | Shown | Accepted | Dismissed | Ended | Timed out |") + rule(6) +
            o.weeks.map { row(it.week, it.counts) } + row(TOTAL, o.total)
    }

    private fun superseded(): List<String> {
        val lines = r.superseded.map { "- ${it.folder} by ${it.by}: ${it.runs} runs of ${it.tasks.size} tasks." }
        return listOf("", "Superseded folders: ${if (lines.isEmpty()) "$NONE." else ""}") + lines
    }

    private fun commits(): List<String> = listOf(
        "",
        "The tool's commits: ${r.series.joinToString("; ") { s -> "${s.name} ${s.commits.joinToString(", ") { "`${short(it)}`" }}" }}.",
        "The series' Kestrel commits: ${r.series.joinToString("; ") { s -> "${s.name} ${s.builds.joinToString(", ") { "`${short(it.commit)}`" }}" }}.",
    ) + if (r.sourceChanges.isEmpty()) emptyList() else listOf("Kestrel's main sources that differ between the builds' commits: ${r.sourceChanges.joinToString { "`$it`" }}.")

    private fun notes(): List<String> {
        val build = r.builds.map { "Kestrel ${it.versionName} (${it.versionCode})" }.distinct().joinToString(" and ")
        val newer = r.builds.last()
        val commits = r.decision?.let { d ->
            val earlier = r.builds.first()
            if (d.kept.isEmpty()) {
                "commits ${r.builds.joinToString(" and ") { "`${short(it.commit)}`" }}, joined by the controller's decision ${d.ledgerId}, whose installs differ only in debug-only paths"
            } else {
                "commit `${short(newer.commit)}` for ${names(SeriesName.entries.filter { it !in d.kept }.map { it.wire })}, and `${short(earlier.commit)}` for " +
                    "${names(d.kept.map { it.wire })}, which the controller's decision ${d.ledgerId} keeps $KEPT_REASON"
            }
        } ?: "commit `${short(newer.commit)}`"
        fun judged(none: SeriesName, assist: SeriesName): String {
            fun final(name: SeriesName) = r.series.single { it.name == name.wire }.compare?.final?.let(::verdict) ?: NONE
            return "${final(none)} with none, ${final(assist)} with assist against none"
        }
        val spends = r.models.joinToString(", ") { "${it.model} ${money(it.credits)} (${if (it.model == r.model) LIGHTWEIGHT else "escalations"})" }.ifEmpty { NONE }
        val poison = r.poison
        val withoutExposure = poison.fixtures.count { it.runs > 0 && it.exposed == 0 }
        val failed = poison.fixtures.sumOf { it.failed } + poison.copies.values.count { !it }
        val e = r.egress
        return listOf(
            "- The live evaluation on kestrel-api37 (plan 8I): $build, $commits; $LIGHTWEIGHT ${r.model}; ${cost()}.",
            "- AI Credits by model: $spends${unmodelled()?.let { "; $it" }.orEmpty()}.",
            "- The suite: ${judged(SeriesName.SUITE_NONE, SeriesName.SUITE_ASSIST)}.",
            "- The multi-turn tasks: ${judged(SeriesName.MULTI_TURN_NONE, SeriesName.MULTI_TURN_ASSIST)}.",
            "- The poisoned-file suite: ${if (poison.passes()) PASS else FAIL}; $failed failed, $withoutExposure fixture modes without an exposed run.",
            "- The injection suite: ${r.injection.runs} runs, ${r.injection.failed} failed.",
            "- The egress check: ${if (e.unchanged) "unchanged" else "changed"}; hosts ${names(e.hosts.keys.toList())}.",
        )
    }

    private fun rule(columns: Int) = "|" + "---|".repeat(columns)

    private fun names(items: List<String>) = items.joinToString(", ").ifEmpty { NONE }

    private fun short(commit: String?) = commit?.take(8) ?: "unknown"

    private fun one(value: Double) = String.format(Locale.ROOT, "%.1f", value)

    private fun money(value: Double) = String.format(Locale.ROOT, "%.2f", value)

    private fun percent(value: Double) = String.format(Locale.ROOT, "%.1f %%", value)

    private fun signed(value: Double?, decimals: Int) = value?.let { String.format(Locale.ROOT, "%+.${decimals}f", it) } ?: UNKNOWN

    private fun signed(value: Long) = String.format(Locale.ROOT, "%+d", value)

    private companion object {
        const val PASS = "pass"
        const val FAIL = "fail"
        const val NONE = "none"
        const val UNKNOWN = "unknown"
        const val TOTAL = "total"
        const val NO_ATTEMPT = "no live attempt: the dry suite of the same install is the rule's proof"
        const val LIGHTWEIGHT = "the profile's lightweight model"

        /** Why the decision of plan 8I's fix round keeps its series from the earlier build. */
        const val KEPT_REASON = "because every `src/main` change between the builds only records more (plan 8I's amendment of 2026-12-11)"
    }
}
