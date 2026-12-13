package dev.kestrel.agent.observe

import dev.kestrel.agent.testing.ScreenBuilder
import dev.kestrel.safety.AgentFreeApps
import dev.kestrel.safety.Redactor
import dev.kestrel.safety.Vault
import dev.kestrel.screen.model.ScreenSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** Spec 11.7's fingerprint of an observation, which tells what a run has seen (plan 9A, Task 7, behaviour 1). */
class FingerprintTest {
    private val builder = ObservationBuilder(Redactor(Vault()), AgentFreeApps(), Quoting.OFF)

    private fun alarms(vararg times: String): ScreenSnapshot = ScreenBuilder.screen("com.google.android.deskclock") {
        text("Alarm", 100, viewId = "toolbar_title")
        val list = list("Alarms", 300, 1800, viewId = "alarms")
        times.forEachIndexed { index, time -> text(time, 320 + index * ScreenBuilder.ROW, parent = list) }
        button("Add alarm", 2000)
    }

    private fun observe(step: Int, snapshot: ScreenSnapshot, previous: Observation? = null, last: String? = null): Observation =
        builder.build(ObservationInput(step, snapshot, "Clock", last = last, previous = previous))

    @Test
    fun theSameScreenSeenAgainHasTheSameFingerprintWhateverItsNumberMarksAndLastLine() {
        val first = observe(1, alarms("7:00", "8:30"))
        val elsewhere = observe(2, ScreenBuilder.screen("com.google.android.deskclock") { text("Timer", 100, viewId = "toolbar_title") }, first)
        val again = observe(7, alarms("7:00", "8:30"), elsewhere, last = "tapped \"Alarm\" (TextView) → another screen")

        assertNotEquals(first.text, again.text)
        assertEquals(first.fingerprint, again.fingerprint)
        assertNotEquals(first.fingerprint, elsewhere.fingerprint)
    }

    @Test
    fun oneDigitChangedInsideALabelGivesAnotherFingerprint() {
        val before = observe(1, alarms("7:00", "8:30"))

        assertNotEquals(before.fingerprint, observe(2, alarms("7:30", "8:30"), before).fingerprint)
    }

    @Test
    fun onlyEachLinesNumberItsMarkTheHeadersNumberAndTheLastLineAreLeftOut() {
        val base = listOf(
            "Observation 3 · App: Clock (com.google.android.deskclock) · Screen: \"Alarm\" · Keyboard: hidden",
            "Last: tapped \"Alarm\" (TextView) → another screen",
            "[1] Text \"Alarm\" @top",
            "[2] List \"Alarms\" scroll down (more below) @middle",
            "[3]* Text \"Room [2] at 7:00\" @middle",
            "[4] Switch \"Alarm 7:00\" checked @middle",
        )
        val renumbered = listOf(
            "Observation 12 · App: Clock (com.google.android.deskclock) · Screen: \"Alarm\" · Keyboard: hidden",
            "[5]* Text \"Alarm\" @top",
            "[6]* List \"Alarms\" scroll down (more below) @middle",
            "[7] Text \"Room [2] at 7:00\" @middle",
            "[8]* Switch \"Alarm 7:00\" checked @middle",
        )
        val fingerprint = Observation.fingerprintOf(base.joinToString("\n"))
        assertEquals(fingerprint, Observation.fingerprintOf(renumbered.joinToString("\n")))

        fun changed(index: Int, line: String) = Observation.fingerprintOf(base.toMutableList().apply { set(index, line) }.joinToString("\n"))
        val others = listOf(
            changed(0, "Observation 3 · App: Clock (com.google.android.deskclock) · Screen: \"Bedtime\" · Keyboard: hidden"),
            changed(0, "Observation 3 · App: Calendar (com.google.android.calendar) · Screen: \"Alarm\" · Keyboard: hidden"),
            changed(2, "[1] Text \"Alarms\" @top"),
            changed(3, "[2] List \"Alarms\" scroll up (more above) @middle"),
            changed(4, "[3]* Text \"Room [3] at 7:00\" @middle"),
            changed(4, "[3]* Text \"Room [2] at 7:30\" @middle"),
            changed(5, "[4] Switch \"Alarm 7:00\" @middle"),
        )
        assertEquals(others.size + 1, (others + fingerprint).toSet().size)
    }
}
