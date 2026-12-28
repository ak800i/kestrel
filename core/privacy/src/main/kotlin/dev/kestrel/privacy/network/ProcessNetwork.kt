package dev.kestrel.privacy.network

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants

/** Whether Android lets this process use the internet. */
internal object ProcessNetwork {
    /**
     * True only when Android refuses this process an IPv4 and an IPv6 socket as "not permitted", as it does in a process
     * that the manifest denies `INTERNET`. Any other failure proves nothing, so it counts as a network. No packet is sent.
     */
    fun isDenied(): Boolean = listOf(OsConstants.AF_INET, OsConstants.AF_INET6).all(::isRefused)

    private fun isRefused(family: Int): Boolean = try {
        Os.close(Os.socket(family, OsConstants.SOCK_DGRAM, 0))
        false
    } catch (e: ErrnoException) {
        e.errno == OsConstants.EPERM
    }
}
