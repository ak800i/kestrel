package dev.kestrel.customization.transfer

import dev.kestrel.customization.store.ApprovedFile
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** What an export or a share holds: the approved revisions that the gate passes, and those that it left out. */
class ExportPlan(val included: List<ApprovedFile>, val leftOut: List<ApprovedFile>) {
    override fun toString(): String = "ExportPlan(included=${included.size}, leftOut=${leftOut.size})"
}

/**
 * An export's or a share's zip (spec 22.3.8): the approved revisions that pass the write gate (D41), each at its path in
 * the folder's layout, and nothing else; [ExportPlan.leftOut] names each that it left out, with the gate's result, for
 * the last screen. Every entry has one fixed time, so that the same revisions give the same zip.
 */
object ZipExport {
    private const val TIME = 315_532_800_000L // 1980-01-01T00:00:00Z, the earliest time that a zip holds

    fun plan(files: List<ApprovedFile>): ExportPlan = ExportPlan(files.filter { it.passes }, files.filterNot { it.passes })

    /** Writes [plan]'s included files to [out] as a zip, and closes [out]. */
    fun write(plan: ExportPlan, out: OutputStream) {
        ZipOutputStream(out).use { zip ->
            for (file in plan.included) {
                check(file.passes) { "Only what the gate passes leaves the store" }
                zip.putNextEntry(ZipEntry(file.path).apply { time = TIME })
                zip.write(file.bytes)
                zip.closeEntry()
            }
        }
    }
}
