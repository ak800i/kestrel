package dev.kestrel.devicetest

import androidx.test.platform.app.InstrumentationRegistry
import dev.kestrel.testavds.AvdRole
import org.junit.Assume.assumeTrue

/**
 * The role of the test AVD that the device tests run on ([AvdRole], from the one registry of the test AVDs,
 * scripts\lib\test-avds.json, which the scripts and :tools:eval read): `scripts\connected-test.ps1` passes it as the
 * instrumentation argument [ARGUMENT]; on a phone it passes none.
 */
object TestAvdRole {
    /** The instrumentation argument that holds the role. */
    const val ARGUMENT = "kestrelAvdRole"

    /** The role that [wire] names, or null for none, as on a phone; throws for a name that is no role. */
    fun of(wire: String?): AvdRole? =
        wire?.let { name -> AvdRole.named(name) ?: throw IllegalArgumentException("$ARGUMENT names no AVD role: $name") }

    /** The role of the test AVD that this run's tests run on, or null on a phone. */
    val current: AvdRole? get() = of(InstrumentationRegistry.getArguments().getString(ARGUMENT))

    /**
     * Skips the test unless it runs on a test AVD whose role serves [needs] ([AvdRole.serves], the rule of the scripts'
     * Test-AvdServesNeed and of :tools:eval): a test that changes what only a test AVD may lose, such as its contacts,
     * photos or brightness, needs [AvdRole.CLEAN] and runs on every test AVD, never on a phone.
     */
    fun assumeServes(needs: AvdRole) {
        val refusal = refusal(current, needs)
        assumeTrue(refusal.orEmpty(), refusal == null)
    }

    /** Why a test that [needs] a role does not run on an AVD of [role] (null for a phone), or null when it runs. */
    fun refusal(role: AvdRole?, needs: AvdRole): String? = when {
        role == null -> "Only on a test AVD of scripts\\lib\\test-avds.json, whose role scripts\\connected-test.ps1 passes as $ARGUMENT"
        !role.serves(needs) -> "Only on the owner's AVD, kestrel-api37"
        else -> null
    }
}
