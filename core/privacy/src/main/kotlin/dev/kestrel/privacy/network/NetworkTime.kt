package dev.kestrel.privacy.network

/**
 * The time against which Kestrel's network checks certificates and credentials (plan 9B, decision 8): one rule for
 * [NetworkGateway]'s certificate checks and the providers' credential clocks. In release builds, and in every debug run
 * that sets nothing, it is the device's clock ([DeviceNetworkTime]); [isDeviceClock] says so at each handshake, so that
 * the platform's own trust decides then, exactly as without this rule.
 */
interface NetworkTime {
    fun nowMillis(): Long

    val isDeviceClock: Boolean
}

/** The device's clock. */
object DeviceNetworkTime : NetworkTime {
    override fun nowMillis(): Long = System.currentTimeMillis()

    override val isDeviceClock: Boolean get() = true
}

/**
 * The app's one [NetworkTime], which the graph gives the gateway and the providers: the device's clock, until a debug
 * build installs another source ([use]) in it, such as the benchmark clock of kestrel-aw. Every read goes to the current
 * source, so a source that is installed after the gateway was built takes effect at the next handshake.
 */
class NetworkClock : NetworkTime {
    @Volatile
    private var source: NetworkTime = DeviceNetworkTime

    fun use(source: NetworkTime) {
        this.source = source
    }

    override fun nowMillis(): Long = source.nowMillis()

    override val isDeviceClock: Boolean get() = source.isDeviceClock

    override fun toString(): String = "NetworkClock(${if (isDeviceClock) "device" else "set"})"
}
