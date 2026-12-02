package dev.kestrel.customization.transfer

import dev.kestrel.customization.store.ApprovedFile
import dev.kestrel.customization.store.CustomizationStore
import java.io.OutputStream
import java.time.LocalDateTime
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * What an export or a share holds: the approved revisions that the gate passes, and those that it left out, each in the
 * store's order. Only [ZipExport.plan] makes one.
 */
class ExportPlan internal constructor(val included: List<ApprovedFile>, val leftOut: List<ApprovedFile>) {
    override fun toString(): String = "ExportPlan(included=${included.size}, leftOut=${leftOut.size})"
}

/**
 * An export's or a share's zip (spec 22.3.8): the approved revisions that pass the write gate (D41), each at its path in
 * the folder's layout, and nothing else; [ExportPlan.leftOut] names each that it left out, with the gate's result, for
 * the last screen. The entries are in the store's order and have one fixed local time, written as it is in every time
 * zone, so that the same revisions give the same zip.
 */
object ZipExport {
    // 1980-01-02 00:00, written as a DOS time alone: Java marks a time before 1980 by the DOS value of 1980-01-01 00:00,
    // and for that value it adds an extra field with the time in the phone's zone.
    private val TIME: LocalDateTime = LocalDateTime.of(1980, 1, 2, 0, 0)

    fun plan(files: List<ApprovedFile>): ExportPlan {
        val ordered = files.sortedWith(compareBy(CustomizationStore.ORDER) { it.path })
        return ExportPlan(ordered.filter { it.passes }, ordered.filterNot { it.passes })
    }

    /** Writes [plan]'s included files to [out] as a zip, and closes [out]. */
    fun write(plan: ExportPlan, out: OutputStream) {
        ZipOutputStream(out).use { zip ->
            for (file in plan.included) {
                check(file.passes) { "Only what the gate passes leaves the store" }
                zip.putNextEntry(ZipEntry(file.path).apply { timeLocal = TIME })
                zip.write(file.bytes)
                zip.closeEntry()
            }
        }
    }
}
