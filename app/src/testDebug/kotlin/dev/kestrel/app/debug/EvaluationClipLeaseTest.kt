package dev.kestrel.app.debug

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EvaluationClipLeaseTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun processStartupSelectsSilenceEvenAfterAnInterruptedSwitchButNotAfterRelease() {
        val marker = folder.root.resolve("lease")
        val first = EvaluationClipLease(marker) { error("interrupted") }
        assertThrows(IllegalStateException::class.java) { first.quiet() }
        val selected = mutableListOf<Boolean>()
        val next = EvaluationClipLease(marker, selected::add)
        next.recover()
        assertEquals(listOf(true), selected)
        next.clear()
        EvaluationClipLease(marker, selected::add).recover()
        assertEquals(listOf(true, false), selected)
    }
}
