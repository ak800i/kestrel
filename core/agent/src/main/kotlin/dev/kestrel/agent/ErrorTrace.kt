package dev.kestrel.agent

import kotlinx.serialization.Serializable

/**
 * Where an unexpected failure of Kestrel's ended a task as [EndReason.KESTREL_ERROR] (plan 9B's fix round 1): the class of
 * the exception and of each cause, outermost first ([exceptions]), and the top [MAX_FRAMES] frames of the innermost cause,
 * where it was thrown ([frames]), each as `class.method(file:line)`. It holds no message, which could hold a screen's text
 * or a value of the owner's, so the debug transcript and a task's line can keep it.
 */
@Serializable
data class ErrorTrace(val exceptions: List<String>, val frames: List<String>) {
    /** The trace as one word of a hook's answer: the classes joined by `<`, then the frames, each after `;`. */
    val wire: String get() = (listOf(exceptions.joinToString("<")) + frames).joinToString(";")

    companion object {
        const val MAX_FRAMES = 8

        fun of(error: Throwable): ErrorTrace {
            val chain = generateSequence(error) { it.cause?.takeIf { cause -> cause !== it } }.take(MAX_CAUSES).toList()
            val frames = chain.last().stackTrace.take(MAX_FRAMES).map { "${it.className}.${it.methodName}(${it.fileName ?: "Unknown Source"}:${it.lineNumber})" }
            return ErrorTrace(chain.map { it.javaClass.name }, frames)
        }

        private const val MAX_CAUSES = 5
    }
}
