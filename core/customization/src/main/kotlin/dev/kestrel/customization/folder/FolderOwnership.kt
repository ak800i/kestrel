package dev.kestrel.customization.folder

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext

/**
 * The one lock of every change of who holds which folder in a process (plan 8D, review I5): the owner's choice, every
 * evaluation session's choice and every session's cleanup run inside it, one at a time, so that no cleanup checks the
 * owner's folder while a choice replaces it. It is reentrant within one coroutine, so that a step that holds it may call
 * another that takes it. Its order is fixed: this lock first, then the evaluation's sessions' lock, then a context's sync
 * lock; no code takes them in another order.
 */
class FolderOwnership {
    private val mutex = Mutex()

    suspend fun <T> exclusive(block: suspend () -> T): T {
        if (coroutineContext[Held]?.ownership === this) return block()
        return mutex.withLock { withContext(Held(this)) { block() } }
    }

    private class Held(val ownership: FolderOwnership) : AbstractCoroutineContextElement(Held) {
        companion object Key : CoroutineContext.Key<Held>
    }

    override fun toString(): String = "FolderOwnership(locked=${mutex.isLocked})"
}
