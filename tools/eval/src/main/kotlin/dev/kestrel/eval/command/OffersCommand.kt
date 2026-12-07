package dev.kestrel.eval.command

import dev.kestrel.eval.device.DeviceKind
import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.report.KestrelBuild
import dev.kestrel.eval.report.OffersRecord

/**
 * `offers --device <serial> [--since <instant>]` (main spec 22.7.4's "Counts"; plan 8I, change 6 and Task 6): the "Ask
 * Kestrel?" offer's counts by ISO week of kestrel-api37's zone, which its scripted runs (`OfferCommandsTest`) left in the
 * activity log, counted on the device by the hook `offer-counts`, so that only counts leave it. It writes them with the
 * installed build into `eval-results\kestrel-api37-offers-<stamp>\offers.json` and prints them, one line per week and one
 * for the total. No offer runs live, so every other device is refused before any hook call. Returns 0.
 */
class OffersCommand(private val environment: Environment, private val command: Command.Offers) {
    fun execute(): Int {
        val session = Session(environment, command.device)
        if (session.device.kind != DeviceKind.EMULATOR) throw Refusal("The offer's counts are read on kestrel-api37 only.")
        return session.guarded {
            val since = command.since?.toString()
            val answer = session.hooks.offerCounts(command.since)
            val record = OffersRecord.of(answer, since, KestrelBuild.current(session.device, session.hooks))
                ?: throw Refusal("Kestrel answered offer-counts in another form; install a build with plan 8I's Task 6.")
            val folder = environment.resultsFolder(session.device.test.folder, "offers")
            record.write(folder)
            record.weeks.forEach { session.console.line("offers=${it.week} ${it.counts.words}") }
            session.console.line("offers=total ${record.total.words}")
            session.console.line("The results are in $folder.")
            0
        }
    }
}
