package dev.kestrel.conversation.goal

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Each queue takes the input before the previous one releases it. No words leave the routing path. */
class PendingInputs {
    private val count = MutableStateFlow(0)
    val pending = count.asStateFlow()

    fun change(started: Boolean) {
        count.update { if (started) it + 1 else it - 1 }
    }
}
