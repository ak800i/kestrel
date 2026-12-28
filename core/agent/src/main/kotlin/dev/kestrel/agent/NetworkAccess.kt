package dev.kestrel.agent

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * The owner's choice on the settings page "Network access" (spec 15, D55): what Kestrel itself may reach on the network
 * for a task. The names are stored, so they are fixed.
 */
@Serializable
enum class NetworkAccess {
    /** Only the AI provider and the hosts of Kestrel's own downloads: the default. */
    @SerialName("restricted")
    RESTRICTED,

    /** Also web searches and the pages that a task reads. */
    @SerialName("full")
    FULL,
}
