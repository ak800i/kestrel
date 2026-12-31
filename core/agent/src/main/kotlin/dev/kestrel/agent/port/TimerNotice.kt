package dev.kestrel.agent.port

/** One clock notification, in wall-clock milliseconds. Only a running countdown has a [due] time. */
data class TimerNotice(val key: String, val posted: Long, val due: Long?, val sortKey: String? = null) {
    override fun toString(): String = "TimerNotice(countdown=${due != null})"
}
