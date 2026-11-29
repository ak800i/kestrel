package dev.kestrel.privacy.network

import dev.kestrel.privacy.logs.LogStore
import dev.kestrel.privacy.logs.NetworkEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.launch

/**
 * Writes the gateway's entries into the encrypted network log in [scope] (design D14 of sub-project 6; plan 6D). A
 * request's start takes its turn in the logs' order before [started] returns, as [LogStore.post] does, so that a request
 * that started before "delete history" is deleted with the history and one that starts later stays (design 9.7 of
 * sub-project 7); only that turn runs on the caller's thread, and the encryption on the store's own dispatcher. The start
 * runs in [scope], never in the request's caller, so that a cancelled caller cannot lose the entry's ID. The end waits
 * for the start's entry and then completes it, so the end never overtakes the start. A start that could not be written
 * fails the end's job, once, which [scope]'s handler reports. OkHttp ends a call once its response is closed or read to
 * its end, so every start whose caller closes its response reaches its end; a response that is never closed leaves its
 * entry running until the next process marks it unfinished.
 */
class NetworkLogWriter(private val logs: LogStore, private val scope: CoroutineScope) : NetworkLogSink {
    override fun started(event: NetworkEvent): NetworkLogEntry {
        val id = scope.async(LogStore.TURN_ON_CALLER, CoroutineStart.UNDISPATCHED) { logs.startNetwork(event) }
        return NetworkLogEntry { end -> scope.launch { logs.finishNetwork(id.await(), end) } }
    }
}
