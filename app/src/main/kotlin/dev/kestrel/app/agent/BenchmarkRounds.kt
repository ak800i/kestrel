package dev.kestrel.app.agent

import dev.kestrel.agent.goal.GoalLimits
import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.agent.port.RequestRecorder
import dev.kestrel.agent.port.ScreenAction

/**
 * Debug builds only (plan 9B): how a round of a benchmark session runs, which only the debug hooks install into
 * [AppGoalEnvironment.benchmark]; a release build has none, so its rounds keep test mode and the conversation's limits,
 * and every action goes through. It changes how Kestrel is driven and observed, never what it decides (decision 16).
 */
internal interface BenchmarkRounds {
    /**
     * Whether a round of the benchmark session [context], whose overrides lift test mode, runs with test mode's recipient
     * rule lifted (decision 6): only on a device that the debug build accepts, for a command, by its [options], that
     * consumed a matching, fresh attestation of the device. False keeps test mode on.
     */
    suspend fun liftsTestMode(options: Map<String, String>, context: CustomizationContext): Boolean

    /** The command's own limits, by its [options], in place of the conversation's (decision 23); null for the conversation's. */
    fun limits(options: Map<String, String>): GoalLimits?

    /** Whether the command, by its [options], was fenced before its round started, which then does not run (R3-2). */
    suspend fun refused(options: Map<String, String>, context: CustomizationContext): Boolean

    /** The gate of each screen action of the command, by its [options], right before it is dispatched (R3-2); null lets every action through. */
    fun actions(options: Map<String, String>, context: CustomizationContext): BenchmarkActionGate?

    /** Where the command, by its [options], records each request that its run sends to a model; null records none. */
    fun requests(options: Map<String, String>, context: CustomizationContext): RequestRecorder?
}

/**
 * A check right before a screen action is dispatched (plan 9B, R3-2): [allows] false drops it unperformed; an action that
 * it allowed ends with [ended], on every path, so that the gate knows which actions still run.
 */
internal interface BenchmarkActionGate {
    suspend fun allows(action: ScreenAction): Boolean

    fun ended(action: ScreenAction)
}
