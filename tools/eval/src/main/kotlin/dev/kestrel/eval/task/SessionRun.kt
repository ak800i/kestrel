package dev.kestrel.eval.task

import dev.kestrel.eval.run.SeriesNetwork

/** What a run's evaluation session has of the file tools (D56): none, those of the evaluation's folder, or those without Android's access. */
enum class FileTools { NONE, ALLOWED, WITHOUT_ACCESS }

/** A task whose every run has an evaluation session of its own, with the [network] access and the [files] of that session, and its number of [liveRuns]. */
data class SessionRun(
    val task: Task,
    val liveRuns: Int,
    val network: SeriesNetwork = SeriesNetwork.RESTRICTED,
    val files: FileTools = FileTools.NONE,
)
