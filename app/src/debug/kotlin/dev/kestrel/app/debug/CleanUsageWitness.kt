package dev.kestrel.app.debug

import dev.kestrel.customization.store.UsageIds
import dev.kestrel.customization.store.UsageRow

/** Historical clean-control diagnostic only. The baseline stays in the process; no row or digest leaves it. */
internal class CleanUsageWitness(private val fingerprint: (List<UsageRow>) -> String) {
    private class Snapshot(val pin: String?, val others: String)

    private var baseline: Snapshot? = null

    @Synchronized
    fun sample(arm: Boolean, rows: List<UsageRow>): String {
        val (pins, others) = rows.partition { it.id == UsageIds.PINS }
        val now = Snapshot(pins.takeIf { it.isNotEmpty() }?.let(fingerprint), fingerprint(others))
        if (arm) {
            baseline = now
            return "witness=armed"
        }
        val before = baseline ?: return "witness=unarmed"
        val pin = when {
            before.pin == now.pin -> "same"
            before.pin == null -> "added"
            now.pin == null -> "removed"
            else -> "changed"
        }
        return "witness=compared pin=$pin others=${if (before.others == now.others) "same" else "changed"}"
    }
}
