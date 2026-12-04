package dev.kestrel.app.customization.screen

import dev.kestrel.app.conversation.ComposerHandoff
import dev.kestrel.app.customization.folder.CustomizationsFolder
import dev.kestrel.conversation.goal.SkillStart
import dev.kestrel.customization.folder.FolderState
import dev.kestrel.customization.skills.SkillFolder
import dev.kestrel.customization.store.CustomizationStore
import java.io.File

/**
 * What the Skills tab's part may do on the Customizations screen (plan 8F, Task 7): read and change the screen's [state],
 * read the store again ([refresh]), and share by the screen's one way of a share ([share]: `CustomizationsModel.offer`).
 */
internal interface SkillsHost {
    val state: CustomizationsState

    fun update(change: (CustomizationsState) -> CustomizationsState)

    suspend fun refresh()

    suspend fun share(gone: String, address: suspend (File) -> String?, prepare: suspend () -> ShareOffer?)
}

/**
 * The Skills tab's actions (spec 22.3.7, 22.3.8 and 22.6.3; plan 8F, Task 7), which [CustomizationsModel] holds and
 * `CustomizationsActions.of` binds: a skill folder opens over the list ([open]); "Run" hands `/name ` to the conversation
 * screen through [handoff], inside Kestrel's process ([run]); "Share" zips the folder's files that the write gate passes
 * and names what it left out ([share]); "Delete", which the tab asked about once, deletes the folder's members at the
 * revisions that the tab showed, inside the folder's sync lock ([delete]). The folders themselves are the screen's state
 * ([CustomizationsState.skills]), which every read of the store renews.
 */
internal class SkillsPart(
    private val store: CustomizationStore,
    private val folder: CustomizationsFolder,
    private val handoff: ComposerHandoff,
    private val host: SkillsHost,
) {
    /** Opens the skill folder [name] over the tab's list, as the store holds it now; one that went says so. */
    suspend fun open(name: String) {
        host.refresh()
        if (shown(name) == null) return host.update { it.copy(open = null, message = CustomizationTexts.SKILL_CHANGED) }
        host.update { it.copy(tab = CustomizationsTab.SKILLS, open = OpenPart.Skill(name)) }
    }

    /**
     * "Run" (spec 22.3.7 and 22.6.3; plan 8F, "Changes to the design" 6): `/name ` goes to [handoff], which the conversation
     * screen takes into an empty field, and [show] brings that screen to the front; only while the `/` list, the one rule
     * of what the owner starts, still holds the skill.
     */
    suspend fun run(name: String, show: () -> Unit) {
        if (store.skills.startable().none { it.name == name }) {
            host.refresh()
            return host.update { it.copy(message = CustomizationTexts.SKILL_CHANGED) }
        }
        handoff.offer(SkillStart.typed(name))
        show()
    }

    /** "Share" (spec 22.3.8 and 22.6.5): the folder's zip, named after the skill, with the files that it left out named. */
    suspend fun share(name: String, address: suspend (File) -> String?) = host.share(CustomizationTexts.SKILL_CHANGED, address) {
        store.skills.sharePlan(name).takeIf { it.included.isNotEmpty() || it.leftOut.isNotEmpty() }?.let { plan ->
            ShareOffer(plan, name, CustomizationTexts.nothingToShare(plan), CustomizationTexts.leftOutOfShare(plan))
        }
    }

    /**
     * "Delete" (spec 22.3.8 and 22.4.5; plan 8F, "Changes to the design" 18): the members of the folder [name] at the
     * revisions that the tab shows, in one store transaction, inside the folder's sync lock, which keeps every document of
     * each member as ignored. A folder that changed since the tab read it stays, and the screen says so; with a folder
     * chosen, the screen names the plain copies that stay there.
     */
    suspend fun delete(name: String) {
        val shown = shown(name)?.files?.associate { it.item to it.approved }
        val deleted = shown != null && folder.deletingItems(shown.keys) { fingerprints -> store.skills.deleteSkill(name, shown, fingerprints) }
        host.refresh()
        if (deleted) {
            host.update { state -> state.copy(open = null, message = if (state.folder.state == FolderState.NONE) null else CustomizationTexts.deletePlainCopies(name)) }
        } else {
            val open = OpenPart.Skill(name).takeIf { shown(name) != null }
            host.update { it.copy(open = open, message = CustomizationTexts.SKILL_CHANGED) }
        }
    }

    private fun shown(name: String): SkillFolder? = host.state.skills.firstOrNull { it.name == name }

    override fun toString(): String = "SkillsPart"

    companion object {
        /** Whether the tab offers "Run" for [folder] (spec 22.6.3): a `SKILL.md` that Kestrel uses and the owner may start with `/`. */
        fun runnable(folder: SkillFolder): Boolean = folder.head?.userInvocable == true
    }
}
