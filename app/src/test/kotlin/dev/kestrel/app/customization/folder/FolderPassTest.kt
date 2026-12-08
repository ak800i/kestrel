package dev.kestrel.app.customization.folder

import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.customization.folder.FolderChoice
import dev.kestrel.customization.folder.FolderOwnership
import dev.kestrel.customization.folder.FolderRecord
import dev.kestrel.customization.folder.FolderSetting
import dev.kestrel.customization.folder.FolderSync
import dev.kestrel.customization.folder.FolderTree
import dev.kestrel.customization.folder.PersistedGrant
import dev.kestrel.customization.folder.TreeRelations
import dev.kestrel.customization.format.Layout
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.testing.MemoryFolder
import dev.kestrel.customization.testing.MemoryFolderSettings
import dev.kestrel.customization.testing.MemoryGrants
import dev.kestrel.customization.testing.MemoryRows
import dev.kestrel.customization.testing.testStore
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The owner's sync pass with its wiring's parts (plan 8D; review round 3, I2). */
class FolderPassTest {
    // A grant change that a process's end left in the setting is finished before the sync reads the folder, and what
    // follows the sync runs after it: the order that AppGraph's one pass keeps for every scheduled sync.
    @Test
    fun anInterruptedGrantChangeIsFinishedBeforeTheSync() = runTest {
        val record = FolderRecord("r1", FolderTree("content://owner", "external", "primary:Documents/Kestrel"))
        val settings = MemoryFolderSettings(FolderSetting(record, taking = "content://cut", releasing = listOf("content://old")))
        val grants = MemoryGrants(
            PersistedGrant(record.tree.uri, read = true, write = true),
            PersistedGrant("content://cut", read = true, write = true),
            PersistedGrant("content://old", read = true, write = true),
        )
        val folder = MemoryFolder()
        val store = testStore(CustomizationContext.Owner, MemoryRows(), { 0L })
        val sync = FolderSync(store, settings, grants, { folder }, { 0L })
        val relations = object : TreeRelations {
            override suspend fun contains(parent: FolderTree, child: FolderTree): Boolean? = false
        }
        val choice = FolderChoice(sync, settings, grants, { folder }, relations, { emptyList() }, { emptySet() }, { "r" }, { ByteArray(it) }, FolderOwnership())
        val order = mutableListOf<String>()

        FolderPass(choice::recover, { sync.sync().also { order += "sync:${grants.persisted().size}" } }, { order += "after" }).run()

        assertEquals(listOf("release content://cut", "release content://old"), grants.calls.take(2))
        assertEquals(listOf("sync:1", "after"), order)
        assertEquals(null to emptyList<String>(), settings.value.taking to settings.value.releasing)
        assertTrue(Layout.README in folder.paths())
    }
}
