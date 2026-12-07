package dev.kestrel.eval.command

import dev.kestrel.eval.Cli
import dev.kestrel.eval.device.FakeAdb
import dev.kestrel.eval.report.KestrelBuild
import dev.kestrel.eval.report.OfferCounts
import dev.kestrel.eval.report.OffersRecord
import dev.kestrel.eval.report.WeekOffers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/** `offers`: the "Ask Kestrel?" offer's counts by week from kestrel-api37, by counts only (spec 22.7.4; plan 8I, Task 6). */
class OffersCommandTest {
    private val fake = FakeEnvironment()

    @Test
    fun offersWritesOffersJsonFromTheHooksAnswerWithTheInstalledBuildAndPrintsTheCounts() {
        fake.adb.hook("OFFER_COUNTS") { "weeks=2026-W49:2/1/0/1/0,2026-W50:1/0/1/0/0 total=3/1/1/1/0" }

        assertEquals(Cli.EXIT_PASSED, fake.cli("offers", "--device", "emulator-5554", "--since", "2026-12-01T00:00:00Z"))

        assertEquals(listOf(mapOf("since" to "2026-12-01T00:00:00Z")), fake.adb.hookCalls("OFFER_COUNTS"))
        val folder = fake.root.resolve("eval-results").resolve("kestrel-api37-offers-20261123-120000")
        val record = OffersRecord.read(folder)
        assertEquals(
            OffersRecord(
                since = "2026-12-01T00:00:00Z",
                weeks = listOf(WeekOffers("2026-W49", OfferCounts(2, 1, 0, 1, 0)), WeekOffers("2026-W50", OfferCounts(1, 0, 1, 0, 0))),
                total = OfferCounts(3, 1, 1, 1, 0),
                kestrel = KestrelBuild(100, "1.0.0", "2026-11-24 09:18:59", FakeEnvironment.COMMIT, dirty = false),
            ),
            record,
        )
        assertTrue(fake.output.contains("offers=2026-W49 shown=2 accepted=1 dismissed=0 ended=1 timedOut=0"))
        assertTrue(fake.output.contains("offers=2026-W50 shown=1 accepted=0 dismissed=1 ended=0 timedOut=0"))
        assertTrue(fake.output.contains("offers=total shown=3 accepted=1 dismissed=1 ended=1 timedOut=0"))
        assertTrue(fake.output.contains("The results are in $folder."))
    }

    @Test
    fun offersRefusesADeviceThatIsNotKestrelApi37BeforeAnyHookCall() {
        val a71 = FakeAdb(serial = "R58N66RVD7Z", model = "SM-A715F", avd = "", sdk = 33)
        a71.hook("OFFER_COUNTS") { "weeks=none total=0/0/0/0/0" }
        fake.devices[a71.serial] = a71

        assertEquals(Cli.EXIT_REFUSED, fake.cli("offers", "--device", a71.serial))

        assertTrue(fake.output.contains("REFUSED: The offer's counts are read on kestrel-api37 only."))
        assertTrue(a71.commands.none { it.startsWith("content call") })
        assertTrue(fake.root.resolve("eval-results").toFile().list().isNullOrEmpty())
    }

    @Test
    fun argumentsParseOffersWithAnInstantAndRefuseASinceThatIsNoInstant() {
        assertEquals(
            Command.Offers("s", Instant.parse("2026-12-07T10:00:00Z")),
            Arguments.parse(listOf("offers", "--device", "s", "--since", "2026-12-07T10:00:00Z")),
        )
        assertEquals(Command.Offers("s"), Arguments.parse(listOf("offers", "--device", "s")))
        for (since in listOf("2026-12-07", "yesterday", "2026-12-07T10:00:00")) {
            val refused = assertThrows(UsageError::class.java) { Arguments.parse(listOf("offers", "--device", "s", "--since", since)) }
            assertEquals("--since takes an ISO-8601 instant, such as 2026-12-07T10:00:00Z, not $since.", refused.message)
        }
        assertThrows(UsageError::class.java) { Arguments.parse(listOf("suite", "--device", "s", "--since", "2026-12-07T10:00:00Z")) }
    }
}
