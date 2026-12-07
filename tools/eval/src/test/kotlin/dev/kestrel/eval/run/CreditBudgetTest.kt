package dev.kestrel.eval.run

import dev.kestrel.eval.Cli
import dev.kestrel.eval.command.FakeEnvironment
import dev.kestrel.eval.egress.PcapBuilder
import dev.kestrel.eval.egress.PcapdroidKeys
import dev.kestrel.eval.egress.fakePcapdroid
import dev.kestrel.eval.hook.HookAnswer
import dev.kestrel.eval.report.Report
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A live series' credit budget (plan 8I, Task 4, I8): its count of the series' run lines, and its stop. */
class CreditBudgetTest {
    private fun line(credits: String?) = RunLine("dark-mode", 1, RunResult.PASS, credits?.let { HookAnswer("state=done credits=$it") }, CheckResult.PASS, Reason.OK)

    // Behaviour 6: the budget counts each line's credits= and unknown as 1.0, and a live series whose spent credits reached
    // its limit starts no further run: the run left gets reason=stopped, the restores run, and the tool ends with 7.
    @Test
    fun aBudgetCountsItsLinesAndASeriesThatSpentItStopsWithExitCode7() {
        val budget = CreditBudget(2.0)
        budget.add(line("0.60"))
        budget.add(line("unknown"))
        budget.add(RunLine.stopped("dark-mode", 2, "unknown"))
        assertEquals(2.6, budget.spent, 1e-9)
        assertFalse(budget.allowsNext())
        assertEquals(0.0, budget.remaining(), 0.0)
        val fresh = CreditBudget(2.0).apply { add(line(null)) }
        assertEquals(0.0, fresh.spent, 0.0)
        assertTrue(fresh.allowsNext())
        assertEquals(2.0, fresh.remaining(), 0.0)

        val fake = FakeEnvironment()
        assertEquals(Cli.EXIT_REFUSED, fake.cli("suite", "--device", "emulator-5554", "--tasks", "hotspot", "--credit-budget", "1"))
        assertEquals(Cli.EXIT_REFUSED, fake.cli("poison", "--device", "emulator-5554", "--live", "--credit-budget", "0"))
        // The hotspot, which each command turns on and each run's setup turns off again, and PCAPdroid for the egress check.
        var on = false
        fake.adb.on("^dumpsys tethering$") { if (on) "  wlan1 - TetheredState" else "  wlan1 - AvailableState" }
        fake.adb.on("^cmd wifi stop-softap$") { on = false; "" }
        fake.adb.on("^dumpsys connectivity$") { "  Capabilities: INTERNET&NOT_RESTRICTED&VALIDATED Transports: WIFI" }
        fake.adb.hook("VOICE") { on = true; "sent" }
        fakePcapdroid(fake.adb) { PcapBuilder().bytes() }
        PcapdroidKeys(fake.root.resolve("eval").resolve("local").resolve("pcapdroid-keys.json")).put("emulator-5554", "a1B2c3D4e5F6g7H8i9J0k1L2m3N4o5P6")
        fake.end = fake.end.replace("credits=0.00", "credits=0.60")

        assertEquals(Cli.EXIT_BUDGET, fake.cli("suite", "--device", "emulator-5554", "--live", "--runs", "3", "--tasks", "hotspot", "--credit-budget", "1"))

        val lines = fake.output.lines().filter { it.startsWith("task=") }
        assertEquals(listOf("pass ok", "pass ok", "fail stopped"), lines.map { "${it.substringAfter("result=").substringBefore(' ')} ${it.substringAfter("reason=")}" })
        assertTrue(fake.output, fake.output.contains("STOPPED: credit budget 1.00 reached (1.20 spent)"))
        assertEquals(2, fake.adb.hookCalls("VOICE").size)
        assertEquals("off", fake.live)
        assertFalse(on)
        assertEquals(listOf("open", "close"), fake.adb.hookCalls("CUSTOMIZATION_EVAL").filter { it["do"] == "open" || it["do"] == "close" }.map { it["do"] })
        val report = Report.read(fake.root.resolve("eval-results").resolve("kestrel-api37-20261123-120000").resolve("report.json"))
        assertEquals(3, report.totals.runs)
    }
}
