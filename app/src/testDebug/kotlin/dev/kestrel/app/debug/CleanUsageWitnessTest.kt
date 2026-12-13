package dev.kestrel.app.debug

import dev.kestrel.customization.store.UsageIds
import dev.kestrel.customization.store.UsageRow
import org.junit.Assert.assertEquals
import org.junit.Test

class CleanUsageWitnessTest {
    @Test
    fun separatesPinWritesFromUnrelatedChangesWithoutReturningAnyRowData() {
        val witness = CleanUsageWitness { rows -> rows.sortedBy { it.id }.joinToString { "${it.id}:${it.payload?.contentToString()}" } }
        val row = UsageRow("fixture", byteArrayOf(1))
        val pin = UsageRow(UsageIds.PINS, byteArrayOf(2))
        assertEquals("witness=unarmed", witness.sample(false, emptyList()))
        assertEquals("witness=armed", witness.sample(true, listOf(row)))
        assertEquals("witness=compared pin=added others=same", witness.sample(false, listOf(pin, row)))
        assertEquals("witness=compared pin=same others=changed", witness.sample(false, listOf(UsageRow(row.id, null))))
        assertEquals("witness=armed", witness.sample(true, listOf(row, pin)))
        assertEquals("witness=compared pin=changed others=same", witness.sample(false, listOf(UsageRow(pin.id, null), row)))
        assertEquals("witness=compared pin=removed others=changed", witness.sample(false, emptyList()))
    }
}
