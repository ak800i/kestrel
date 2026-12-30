package dev.kestrel.app.agent

import dev.kestrel.agent.AgentSettings
import dev.kestrel.agent.guidance.GuidancePin
import dev.kestrel.agent.port.DataPort
import dev.kestrel.screen.act.OwnActions
import dev.kestrel.screen.act.Touch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What the debug hooks read of the newest rounds (plan 6B-basefix; design 14.4 of sub-project 7). */
class RoundEvidencesTest {
    @Test
    fun eachRoundCountsItsTouchesAndItsSignalsAndTheNewestSixteenStay() {
        val evidences = RoundEvidences()
        val witness = object : TaskWitness {
            override fun said(text: String) = Unit

            override fun asked(question: String) = Unit

            override fun watch(data: DataPort): DataPort = data

            override fun settings(settings: AgentSettings) = Unit

            override fun pinned(pin: GuidancePin) = Unit

            override val evidence: TaskEvidence get() = TaskEvidence(listOf("Done."), markerInData = true)
        }

        val round = evidences.start(1, witness)
        round.touched(signal = false)
        round.touched(signal = true)
        round.classified(Touch(false, 0, 4098, 0, 0, sinceNodeActionMillis = null, lagMillis = 3, afterReturnMillis = null))
        round.classified(Touch(false, 0, 4098, 0, 0, sinceNodeActionMillis = 20, lagMillis = 0, afterReturnMillis = 20))
        round.classified(Touch(true, 0, 4098, 0, 0, sinceNodeActionMillis = 800, lagMillis = 2))
        round.classified(Touch(true, 5, 4098, 1, 0, sinceNodeActionMillis = 900, lagMillis = 1))
        round.classified(Touch(false, -1, 4098, 0, 0, sinceNodeActionMillis = 910, lagMillis = 4))
        round.classified(Touch(true, -1, 4098, 0, 0, sinceNodeActionMillis = 950, lagMillis = 5))
        round.classified(Touch(true, -1, 4098, 1, 0, sinceNodeActionMillis = 990, lagMillis = 0))
        round.classified(OwnActions.signal())

        val times = "c-/3@-,c20/0@20,a800/2,o900/1,k910/4,g950/5,i990/0,s-/-"
        assertEquals(RoundEvidences.Evidence(2, 1, TaskEvidence(listOf("Done."), markerInData = true), times), evidences.of(1))
        for (command in 2..RoundEvidences.MAX + 1) evidences.start(command, TaskWitness.NONE)
        assertNull(evidences.of(1))
        assertEquals(RoundEvidences.Evidence(touchTimes = "none"), evidences.of(RoundEvidences.MAX + 1))
    }
}
