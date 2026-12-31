package dev.kestrel.agent

import dev.kestrel.agent.memory.Routine
import dev.kestrel.agent.memory.RoutineStep
import dev.kestrel.agent.port.DataResult
import dev.kestrel.agent.port.IntentSpec
import dev.kestrel.agent.port.TimerNotice
import dev.kestrel.agent.testing.FakeGuidance
import dev.kestrel.agent.testing.ScriptedModel.Companion.call
import dev.kestrel.agent.tools.Tools
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TimerTest {
    private val start = call("set_timer", null, null, null, "seconds" to 300)
    private val finish = call("finish", null, null, null, "summary" to "Your timer is running.", "evidence" to listOf(mapOf("step" to 1)))
    private val request = "start a 5 minute timer"

    private fun harness() = Harness(Screens.chats(), listOf(start, finish)).apply {
        data.answer(Tools.SET_TIMER, DataResult.Opens(IntentSpec("android.intent.action.SET_TIMER", packageName = CLOCK), "Asked.", front = false))
    }

    private fun Harness.notice(key: String = "timer", seconds: Int = 300): TimerNotice {
        val now = clock.time.toInstant().toEpochMilli()
        return TimerNotice(key, now, now + seconds * 1000L)
    }

    private suspend fun Harness.unverified() {
        val report = run(request)
        assertEquals(EndReason.UNVERIFIED, report.end)
        assertTrue(report.detail.orEmpty().contains("timer"))
        assertNull(report.summary)
        assertEquals(1, screen.sent.size)
        assertTrue(report.acted)
        assertTrue(report.ledger.any { "timer" in it })
    }

    @Test
    fun noAccessDoesNotTurnTheRequestIntoProofOrStartASecondTimer() = runTest {
        harness().unverified()
    }

    @Test
    fun aMatchingOlderCountdownEvenRepostedIsNotTheRequestedTimer() = runTest {
        harness().apply {
            val timer = notice()
            data.timerNotices = { listOf(if (screen.sent.isEmpty()) timer.copy(posted = timer.posted - 1000) else timer) }
        }.unverified()
    }

    @Test
    fun aNewNoticeOfTheWrongLengthDoesNotProveTheRequest() = runTest {
        harness().apply {
            data.timerNotices = { if (screen.sent.isEmpty()) emptyList() else listOf(notice(seconds = 301)) }
        }.unverified()
    }

    @Test
    fun aPausedOrAmbiguousCountdownOrAReusedDeadlineIsNotProof() = runTest {
        for (case in listOf("paused", "several", "same end", "stale")) {
            harness().apply {
                val timer = notice()
                data.timerNotices = {
                    when {
                        screen.sent.isEmpty() -> if (case == "same end") listOf(timer.copy(key = "older")) else emptyList()
                        case == "paused" -> listOf(timer.copy(due = null))
                        case == "several" -> listOf(timer, timer.copy(key = "another"))
                        case == "stale" -> listOf(timer.copy(posted = timer.posted - 1))
                        else -> listOf(timer)
                    }
                }
            }.unverified()
        }
    }

    @Test
    fun aDelayedNewCountdownProvesTheTimerAndNamesItsDurationForTheAudit() = runTest {
        val h = harness()
        var reads = 0
        h.data.timerNotices = { app ->
            assertEquals(CLOCK, app)
            if (h.screen.sent.isEmpty() || reads++ == 0) emptyList() else listOf(h.notice())
        }
        assertEquals(EndReason.FINISHED, h.run(request).end)
        assertTrue("missing verified result", "300 s timer is running" in h.text(h.model.audits.single()))
        assertEquals(1, h.screen.sent.size)
    }

    @Test
    fun theClocksCustomCountdownNamesItsStartStateAndExactLength() = runTest {
        val h = harness()
        val now = h.clock.time.toInstant().toEpochMilli()
        val timer = TimerNotice("timer", now, null, "1 0|↺234|RUNNING|▶10:20:00.000|Σ0:05:00|Δ0:00:00|⏳0:05:00")
        h.data.timerNotices = { if (h.screen.sent.isEmpty()) emptyList() else listOf(timer) }
        assertEquals(EndReason.FINISHED, h.run(request).end)
        assertTrue(h.model.audits.isNotEmpty())
    }

    @Test
    fun aLatePostDoesNotTurnALongerCustomTimerIntoTheRequestedOne() = runTest {
        harness().apply {
            val now = clock.time.toInstant().toEpochMilli()
            val timer = TimerNotice("timer", now + 1100, null, "1 0|↺234|RUNNING|▶10:20:00.000|Σ0:05:01|Δ0:00:00|⏳0:05:01")
            screen.beforeAct = { clock.time = clock.time.plusSeconds(2) }
            data.timerNotices = { if (screen.sent.isEmpty()) emptyList() else listOf(timer) }
        }.unverified()
    }

    @Test
    fun aLostTimerDuringAnUnavailableAuditCannotBeReadAsRunning() = runTest {
        val audit = buildJsonObject { put("audit", "error"); put("error", "Timeout") }
        val h = Harness(Screens.chats(), listOf(start, finish, audit))
        h.data.answer(Tools.SET_TIMER, DataResult.Opens(IntentSpec("android.intent.action.SET_TIMER", packageName = CLOCK), "Asked.", front = false))
        h.data.timerNotices = { if (h.screen.sent.isEmpty() || h.model.audits.isNotEmpty()) emptyList() else listOf(h.notice()) }
        h.unverified()
    }

    @Test
    fun aCancellationOrReplacementDuringTheAuditInvalidatesTheResult() = runTest {
        for (replacement in listOf(false, true)) {
            harness().apply {
                data.timerNotices = {
                    when {
                        screen.sent.isEmpty() -> emptyList()
                        model.audits.isEmpty() -> listOf(notice())
                        replacement -> listOf(notice("another"))
                        else -> emptyList()
                    }
                }
            }.unverified()
        }
    }

    @Test
    fun theSameKeyAfterAPauseOrExpiryIsNotProof() = runTest {
        for (case in listOf("paused", "expired", "changed")) {
            harness().apply {
                val timer = notice()
                data.timerNotices = {
                    when {
                        screen.sent.isEmpty() -> emptyList()
                        model.audits.isEmpty() -> listOf(timer)
                        case == "paused" -> listOf(timer.copy(due = null))
                        case == "changed" -> listOf(timer.copy(due = timer.due!! + 1000))
                        else -> listOf(timer).also { clock.elapsed = 301_000 }
                    }
                }
            }.unverified()
        }
    }

    @Test
    fun aRoutineCannotClaimAnUnverifiedTimerOrRetryItWithTheModel() = runTest {
        val h = harness()
        val step = RoutineStep(Tools.SET_TIMER, arguments = buildJsonObject { put("seconds", 300) })
        h.guidance.routines += FakeGuidance.pinned(Routine(name = "Tea", phrasings = listOf(request), slots = emptyList(), steps = listOf(step)))
        h.unverified()
        assertTrue(h.model.requests.isEmpty())
    }

    private companion object {
        const val CLOCK = "com.google.android.deskclock"
    }
}
