package dev.kestrel.conversation.model

import dev.kestrel.agent.EndReason
import org.junit.Assert.assertEquals
import org.junit.Test

class TaskOutcomeTest {
    @Test
    fun onlyAFinishedTaskIsDone() {
        assertEquals(listOf(EndReason.FINISHED), EndReason.entries.filter { TaskOutcome.of(it) == TaskOutcome.DONE })
        assertEquals(listOf(EndReason.UNVERIFIED), EndReason.entries.filter { TaskOutcome.of(it) == TaskOutcome.NOT_VERIFIED })
    }

    @Test
    fun theOwnersStopIsNoFailure() {
        assertEquals(TaskOutcome.STOPPED, TaskOutcome.of(EndReason.CANCELLED))
        assertEquals(TaskOutcome.STOPPED, TaskOutcome.of(EndReason.DECLINED))
        assertEquals(TaskOutcome.COULD_NOT, TaskOutcome.of(EndReason.PROVIDER))
        assertEquals(TaskOutcome.COULD_NOT, TaskOutcome.of(EndReason.FAILED_BY_MODEL))
    }
}
