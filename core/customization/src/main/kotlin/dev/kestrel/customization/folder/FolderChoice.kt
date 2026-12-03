package dev.kestrel.customization.folder

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException

/**
 * What Android's folder picker returned (spec 22.4.2): its address; the tree's identity when the address is a tree address
 * (`DocumentsContract.isTreeUri`), else null; and whether the result's flags hold read, write and persistable access.
 * toString prints only the flags.
 */
data class PickResult(val uri: String, val tree: FolderTree?, val read: Boolean, val write: Boolean, val persistable: Boolean) {
    override fun toString(): String = "PickResult(tree=${tree != null}, read=$read, write=$write, persistable=$persistable)"
}

/** The grant's checks (spec 22.4.2 and 22.9.1) in the order in which [FolderChoice] runs them; each is its fixed word. */
enum class GrantCheck(val wire: String) {
    TREE("tree"),
    DISJOINT("disjoint"),
    FLAGS("flags"),
    PERSISTED("persisted"),
    CREATE("create"),
    CHILDREN("children"),
    PROBE("probe"),
}

/** A choice's result: the folder that replaced the old one, or the check that refused the pick. */
sealed interface Choice {
    /** [record] is the folder now; [probeLeft] says that its probe could not be deleted and stays as a hidden file. */
    data class Chosen(val record: FolderRecord, val probeLeft: Boolean) : Choice

    data class Refused(val check: GrantCheck) : Choice
}

/**
 * Whether a picked folder replaces a context's folder (spec 22.4.2 and 22.9.1; plan 8D), inside [ownership], the one lock
 * of every folder's ownership in the process (the owner's choice, every session's choice and every session's cleanup),
 * and then the sync's lock ([FolderSync.exclusive]): the tree check; the disjointness from every folder of [apart] (the
 * owner's folder for a session's pick, the open sessions' folders for the owner's in a debug build; read before the sync's
 * lock, see [chosen]), before anything is
 * taken or written; the result's flags, and the grant taken with only them and read back from the persisted grants with
 * both; the folder's flags and its children; and a probe of [random] bytes written, read back and deleted.
 *
 * Every grant change has a durable record before it happens and is finished after a process's end (review I5): a grant
 * that this choice takes and that no record held is recorded in [FolderSetting.taking] before it is taken; a refusal or a
 * cancellation releases it and clears the record, without being cancelled itself; on success, the new record is stored
 * in one write with the old grant to release ([FolderSetting.releasing]), which is released and cleared after it. [recover]
 * and the start of every choice finish whatever a process's end left. A grant is never released when it is the record's
 * or one of [keep] at that moment. A pick of the folder in use keeps its record, so that what Kestrel wrote there stays
 * its own.
 */
class FolderChoice(
    private val sync: FolderSync,
    private val settings: FolderSettings,
    private val grants: GrantPort,
    private val open: (FolderRecord) -> FolderPort,
    private val relations: TreeRelations,
    private val apart: suspend () -> List<FolderTree>,
    private val keep: suspend () -> Set<String>,
    private val newId: () -> String,
    private val random: (Int) -> ByteArray,
    private val ownership: FolderOwnership,
) {
    /**
     * [apart] is read under [ownership] alone, before the sync's lock: in a debug build it reads the evaluation's sessions
     * under their lock, which [FolderOwnership]'s order puts before the sync's (the whole-plan review, M1).
     */
    suspend fun chosen(pick: PickResult): Choice = ownership.exclusive {
        val apart = apart()
        sync.exclusive {
            finishGrants()
            check(pick, apart)
        }
    }

    /**
     * Finishes the grant changes that a choice cut off by a process's end left ([FolderSetting.taking] and
     * [FolderSetting.releasing]), and a Delete all's manifest ([FolderSetting.deleting], by [FolderSync.exclusive]);
     * Kestrel's start runs it before the first sync, and a session's cleanup before its steps.
     */
    suspend fun recover() = ownership.exclusive { sync.exclusive { finishGrants() } }

    private suspend fun finishGrants() = withContext(NonCancellable) {
        val setting = settings.setting()
        if (setting.taking == null && setting.releasing.isEmpty()) return@withContext
        val keeping = keep()
        (listOfNotNull(setting.taking) + setting.releasing).distinct()
            .filter { it != setting.record?.tree?.uri && it !in keeping }
            .forEach { grants.release(it) }
        settings.setSetting(settings.setting().copy(taking = null, releasing = emptyList()))
    }

    private suspend fun check(pick: PickResult, apart: List<FolderTree>): Choice {
        val tree = pick.tree ?: return Choice.Refused(GrantCheck.TREE)
        if (apart.any { Disjointness.of(tree, it, relations) != Relation.DISJOINT }) return Choice.Refused(GrantCheck.DISJOINT)
        if (!(pick.read && pick.write && pick.persistable)) return Choice.Refused(GrantCheck.FLAGS)
        val old = settings.setting().record
        val record = old?.takeIf { it.tree == tree } ?: FolderRecord(newId(), tree)
        val heldBefore = grants.persisted().any { it.uri == pick.uri }
        val mayRelease = !heldBefore && pick.uri !in keep()
        // The grant that this choice takes is recorded before it is taken, so that a process's end never leaves it unknown.
        if (mayRelease) settings.setSetting(settings.setting().copy(taking = pick.uri))
        return try {
            when (val taken = checkTaken(pick, record)) {
                is Choice.Refused -> taken.also { if (mayRelease) rollBack(pick.uri) }
                is Choice.Chosen -> chosen(pick, record, old, taken.probeLeft)
            }
        } catch (e: CancellationException) {
            if (mayRelease) rollBack(pick.uri)
            throw e
        }
    }

    // The checks from the take to the probe: the refused check, or the chosen record with whether its probe was left.
    private suspend fun checkTaken(pick: PickResult, record: FolderRecord): Choice {
        try {
            grants.take(pick.uri, pick.read, pick.write)
        } catch (e: SecurityException) {
            return Choice.Refused(GrantCheck.PERSISTED)
        }
        val held = grants.persisted().firstOrNull { it.uri == pick.uri }
        if (held == null || !held.read || !held.write) return Choice.Refused(GrantCheck.PERSISTED)
        val port = open(record)
        val flags = try {
            port.flags()
        } catch (e: IOException) {
            return Choice.Refused(GrantCheck.CREATE)
        }
        if (!flags.canCreate) return Choice.Refused(GrantCheck.CREATE)
        try {
            port.children(null)
        } catch (e: IOException) {
            return Choice.Refused(GrantCheck.CHILDREN)
        }
        val probed = probe(port) ?: return Choice.Refused(GrantCheck.PROBE)
        return Choice.Chosen(record, probeLeft = !probed)
    }

    // Success: the new record and the old grant to release in one write, then the release, which no cancellation stops.
    private suspend fun chosen(pick: PickResult, record: FolderRecord, old: FolderRecord?, probeLeft: Boolean): Choice = withContext(NonCancellable) {
        if (record != old) {
            val release = listOfNotNull(old?.tree?.uri?.takeIf { it != pick.uri && it !in keep() })
            // A new folder's setting starts clean. The old folder's pending Delete all is finished already
            // (FolderSync.exclusive); its ignored documents and its README write name documents of the old folder, which
            // Kestrel no longer uses.
            settings.setSetting(FolderSetting(record, releasing = release))
            settings.setCursor(ScanCursor(record.id))
            finishGrants()
        } else if (settings.setting().taking != null) {
            // The folder in use, picked again after its grant was lost: the grant is the record's now.
            settings.setSetting(settings.setting().copy(taking = null))
        }
        Choice.Chosen(record, probeLeft)
    }

    // A refused or cancelled choice gives back the grant that it took and clears its record, without being cancelled itself.
    private suspend fun rollBack(uri: String) = withContext(NonCancellable) {
        grants.release(uri)
        settings.setSetting(settings.setting().copy(taking = null))
    }

    // Check 4: a probe with new random bytes, written and read back with the same bytes, then deleted. Null when the check
    // failed; else whether the probe was deleted.
    private suspend fun probe(port: FolderPort): Boolean? {
        val bytes = random(PROBE_BYTES)
        val probe = try {
            port.createProbe(bytes)
        } catch (e: IOException) {
            return null
        }
        val back = try {
            port.read(probe.id, PROBE_BYTES)
        } catch (e: IOException) {
            null
        }
        val deleted = try {
            port.deleteProbe(probe)
        } catch (e: IOException) {
            false
        }
        return if (back is DocumentBytes.Whole && back.bytes.contentEquals(bytes)) deleted else null
    }

    override fun toString(): String = "FolderChoice"

    private companion object {
        const val PROBE_BYTES = 32
    }
}
