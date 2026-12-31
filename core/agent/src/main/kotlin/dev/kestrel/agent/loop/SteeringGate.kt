package dev.kestrel.agent.loop

import dev.kestrel.agent.EndReason
import dev.kestrel.agent.goal.GoalPort
import dev.kestrel.agent.goal.SPOKEN_INPUT_MILLIS
import dev.kestrel.agent.guidance.RunCourse
import dev.kestrel.agent.port.ActionGate
import dev.kestrel.agent.port.ActionOutcome
import dev.kestrel.agent.port.ScreenAction
import dev.kestrel.agent.port.ScreenPort
import dev.kestrel.agent.tools.AgentCall
import dev.kestrel.agent.tools.Tools
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** A proposal never outlives a correction (spec 11.2). Only the model turn drains the inbox. */
internal class SteeringGate(private val goal: GoalPort, private val limits: Limits) {
    class Withdrawn : Exception(null, null, false, false)

    // Check the queues first: the conversation adds the message to the inbox before releasing the input.
    fun clear(): Boolean = (goal.pendingInputs?.value ?: 0) == 0 && !goal.steeringWaiting

    suspend fun awaitInput() {
        val inputs = goal.pendingInputs ?: return
        if (inputs.value == 0) return
        limits.waiting {
            withTimeoutOrNull(SPOKEN_INPUT_MILLIS) { inputs.first { it == 0 } } ?: throw Ended(EndReason.CANCELLED, RunCourse.OUTSIDE)
        }
    }

    suspend fun before(call: AgentCall) {
        val tool = call.tool
        if (call is AgentCall.Memory.Recall || tool in NAVIGATION) return
        if (tool in Tools.LASTING || tool in Tools.NEEDS_SCREEN || tool in Tools.WEB) {
            awaitInput()
            check()
        }
    }

    fun check() {
        if (!clear()) throw Withdrawn()
    }

    /** The port may wait for a card or gesture. Its last check must still satisfy any clock policy. */
    suspend fun dispatch(screen: ScreenPort, action: ScreenAction, policy: ActionGate? = null): ActionOutcome {
        var withdrawn = false
        val outcome = screen.act(action) { act ->
            suspend fun guarded(authorized: () -> Boolean): ActionOutcome = act {
                authorized() && clear().also { if (!it) withdrawn = true }
            }
            if (policy == null) guarded { true } else policy.through(::guarded)
        }
        if (withdrawn && !outcome.done) throw Withdrawn()
        return outcome
    }

    companion object {
        private val NAVIGATION = setOf(Tools.SCROLL, Tools.HOME, Tools.BACK, Tools.WAIT, Tools.LOOK_CLOSER, Tools.FINISH)
    }
}
