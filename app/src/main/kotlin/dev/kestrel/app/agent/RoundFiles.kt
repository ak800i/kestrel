package dev.kestrel.app.agent

import dev.kestrel.agent.AgentSettings
import dev.kestrel.agent.port.FilePort
import dev.kestrel.datatools.files.AndroidFiles
import dev.kestrel.datatools.files.FileAccess

/**
 * What the file tools (D56) need from Kestrel's parts: Android's [access], and the path of the folder that the owner chose
 * for his customizations ([ownFolder]), which they stay out of.
 */
internal class RoundFiles(private val access: FileAccess, private val ownFolder: suspend () -> String?) {
    fun allowed(): Boolean = access.allFiles()

    /** The file tools of a round with [settings]. */
    fun round(settings: AgentSettings): FilePort = AndroidFiles(access, settings.agentFree::isAgentFree, ownFolder)

    override fun toString(): String = "RoundFiles"
}
