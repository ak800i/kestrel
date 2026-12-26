package dev.kestrel.app.debug

import dev.kestrel.agent.port.AlarmIdentity
import dev.kestrel.app.agent.MemorySettings
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/**
 * The review of plan 9C: an evaluation session's clock protection is Kestrel's own decision, never a hook caller's flag,
 * so an evaluation session on the A71 closes the clock also when its opener did not ask for it.
 */
class EvaluationClockProtectionTest {
    private val registered = EvaluationClockProtection.registered(File("../scripts/lib/test-avds.json").readText())
    private val clock = TestPolicyClock(LocalDate.of(2031, 2, 2).atTime(8, 0).atZone(ZoneId.of("UTC")))

    @Test fun onlyARegisteredTestAvdIsUnprotected() {
        assertEquals(setOf("kestrel-api37", "kestrel-api37b", "kestrel-aw", "kestrel-aw2", "kestrel-aw3", "kestrel-release-test"), registered)
        assertFalse(EvaluationClockProtection.of("ranchu", "kestrel-api37", registered, clock).protects)
        assertFalse(EvaluationClockProtection.of("ranchu", "kestrel-api37b", registered, clock).protects)
        // The benchmark AVDs hold no owner's data, and AndroidWorld's clock tasks use their clocks (plan 9B).
        assertFalse(EvaluationClockProtection.of("ranchu", "kestrel-aw", registered, clock).protects)
        // A phone (the A71's hardware is qcom), also one whose property claims a test AVD's name, an emulator that is not
        // registered, such as the owner's zoran, and an emulator whose AVD name cannot be read are protected.
        for ((hardware, avd) in listOf("qcom" to "", "qcom" to "kestrel-api37", "ranchu" to "zoran", "ranchu" to "", "ranchu" to null, "goldfish" to null)) {
            assertTrue("$hardware $avd", EvaluationClockProtection.of(hardware, avd, registered, clock).protects)
        }
        assertTrue(EvaluationClockProtection.of("ranchu", "kestrel-api37", EvaluationClockProtection.registered(null), clock).protects)
        assertTrue(EvaluationClockProtection.of("ranchu", "kestrel-api37", EvaluationClockProtection.registered("{\"avds\": 3}"), clock).protects)
    }

    @Test fun aProtectedSessionHasItsPolicyFromItsCreationAndWhenItOpensAgain() = runTest {
        val table = MemorySettings.table()
        val protection = EvaluationClockProtection.of("qcom", null, registered, clock)
        protection.created(table.store)
        assertTrue(SessionClockPolicy(table.store, clock).installed())
        assertNotNull(protection.policy(table.store))
        // Opened again with its policy lost: the policy is still there, and it denies.
        table.delete(SessionClockPolicy.KEY.name)
        val reopened = checkNotNull(protection.policy(table.store))
        val alarm = AlarmIdentity("K123abcd", LocalTime.NOON, emptySet(), LocalDate.of(2031, 2, 3), null)
        assertNull(reopened.authorize(alarm))
    }

    @Test fun aSessionOnARegisteredTestAvdKeepsTheClockAsBefore() = runTest {
        val table = MemorySettings.table()
        val protection = EvaluationClockProtection.of("ranchu", "kestrel-api37b", registered, clock)
        protection.created(table.store)
        assertFalse(SessionClockPolicy(table.store, clock).installed())
        assertNull(protection.policy(table.store))
    }
}
