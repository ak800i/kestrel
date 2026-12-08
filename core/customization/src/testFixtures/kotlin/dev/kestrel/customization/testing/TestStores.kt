package dev.kestrel.customization.testing

import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.customization.gate.WriteGate
import dev.kestrel.customization.learning.LearningGroupSteps
import dev.kestrel.customization.store.CustomizationRows
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.Ids

/**
 * A store of customizations for a test, built as every store that Kestrel makes is (plan 8H's whole-plan review): with the
 * learning loop's group steps ([LearningGroupSteps.all]), so that its drafted groups are approved and dropped by their real
 * policy.
 */
fun testStore(
    context: CustomizationContext,
    rows: CustomizationRows,
    clock: () -> Long,
    newId: () -> String = Ids::random,
    gate: WriteGate = WriteGate(),
): CustomizationStore = CustomizationStore(context, rows, clock, LearningGroupSteps.all, newId, gate)
