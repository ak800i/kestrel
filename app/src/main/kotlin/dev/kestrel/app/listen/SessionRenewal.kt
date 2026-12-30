package dev.kestrel.app.listen

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch

/**
 * Lets a change of what an open voice session loaded with, such as Kestrel's names or its voice, count by itself (design
 * spec, section 8.3): [renew] opens the session again in [scope] through [reopen] (`Listening.reopen`), at once or when
 * nothing needs it any more, and [pending] says so until then. A newer change takes an earlier one's place.
 */
internal class SessionRenewal(private val scope: CoroutineScope, private val reopen: suspend (waits: () -> Unit) -> Unit) {
    private val waiting = MutableStateFlow(false)

    /** Whether the session still works as before the change, because a call, a task or a reply needs it. */
    val pending: StateFlow<Boolean> = waiting.asStateFlow()

    // Guarded by this object: the newest change's reopening.
    private var reopening: Job? = null

    fun renew() = synchronized(this) {
        drop()
        reopening = scope.launch {
            val self = currentCoroutineContext().job
            reopen { show(true, self) }
            show(false, self)
        }
    }

    /** Takes back a reopening that has not ended, because the session opens again without it. */
    fun drop() = synchronized(this) {
        reopening?.cancel()
        waiting.value = false
    }

    // A reopening that a newer change replaced shows nothing any more.
    private fun show(on: Boolean, self: Job) = synchronized(this) { if (self.isActive) waiting.value = on }
}
