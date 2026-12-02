package dev.kestrel.app.providers

import dev.kestrel.privacy.network.LoopbackServer
import dev.kestrel.providers.signin.LoopbackAddresses
import dev.kestrel.providers.signin.LoopbackSession
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** The adapter over `:core:privacy`'s loopback server (design D10), on the JVM with a real server on 127.0.0.1. */
class LoopbackListenerAdapterTest {
    // The bind's result comes back to the sign-in through a dispatch, which drops it when the sign-in was cancelled, or,
    // when the bind finished before the sign-in suspended, without one.
    @Test
    fun aSignInOnAnotherDispatcherThatIsCancelledWhileTheServerBindsClosesTheBoundServer() =
        cancelWhileTheServerBinds(Dispatchers.Default)

    // The bind runs on the sign-in's own dispatcher, so withContext returns its result also to a cancelled sign-in.
    @Test
    fun aSignInOnTheBindsDispatcherThatIsCancelledWhileTheServerBindsClosesTheBoundServer() =
        cancelWhileTheServerBinds(Dispatchers.IO)

    private fun cancelWhileTheServerBinds(signInDispatcher: CoroutineDispatcher) = runBlocking {
        lateinit var signIn: Job
        var bound: LoopbackServer.Session? = null
        var opened: LoopbackSession? = null
        val adapter = LoopbackListenerAdapter { ipv6, port, path ->
            signIn.cancel()
            LoopbackServer().open(ipv6, port, path).also { bound = it }
        }

        signIn = launch(signInDispatcher, CoroutineStart.LAZY) { opened = adapter.open(LoopbackAddresses.IPV4, null, "/auth/callback") }
        signIn.join()

        assertNull(opened)
        // The port is free again: a new server can take it.
        val again = LoopbackServer().open(false, bound!!.port, "/auth/callback")
        assertNotNull(again)
        again!!.close()
    }
}
