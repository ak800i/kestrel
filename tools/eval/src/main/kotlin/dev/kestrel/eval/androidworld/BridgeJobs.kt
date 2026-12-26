package dev.kestrel.eval.androidworld

/**
 * The PC side's bridge processes of an attempt (plan 9B, R3-2): a job is named by its root process's ID, and [end] ends
 * the root and every process below it; [left] gives those of them that still run.
 */
interface BridgeJobs {
    fun end(job: Long)

    fun left(job: Long): List<Long>

    /** The processes of this PC, through [ProcessHandle]. */
    object Local : BridgeJobs {
        override fun end(job: Long) {
            val root = ProcessHandle.of(job).orElse(null) ?: return
            root.descendants().forEach { it.destroyForcibly() }
            root.destroyForcibly()
        }

        override fun left(job: Long): List<Long> {
            val root = ProcessHandle.of(job).orElse(null)?.takeIf { it.isAlive } ?: return emptyList()
            return (listOf(root) + root.descendants().toList()).filter { it.isAlive }.map { it.pid() }
        }
    }
}
