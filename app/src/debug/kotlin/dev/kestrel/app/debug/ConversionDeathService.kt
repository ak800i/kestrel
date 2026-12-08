package dev.kestrel.app.debug

import android.app.Application
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import android.system.Os
import androidx.room.Room
import dev.kestrel.agent.guidance.CustomizationContext
import dev.kestrel.agent.memory.Routine
import dev.kestrel.agent.memory.RoutineStep
import dev.kestrel.app.KestrelApplication
import dev.kestrel.app.ProcessRole
import dev.kestrel.app.SettingKeys
import dev.kestrel.app.customization.LegacyKeys
import dev.kestrel.app.customization.RoomCustomizationRows
import dev.kestrel.customization.conversion.ConversionState
import dev.kestrel.customization.conversion.LegacyFact
import dev.kestrel.customization.conversion.LegacyFactKind
import dev.kestrel.customization.conversion.LegacyMemory
import dev.kestrel.customization.conversion.LegacyRouteNote
import dev.kestrel.customization.conversion.MemoryConversion
import dev.kestrel.customization.learning.LearningGroupSteps
import dev.kestrel.customization.store.CustomizationRows
import dev.kestrel.customization.store.CustomizationStore
import dev.kestrel.customization.store.CustomizationTables
import dev.kestrel.customization.store.Fingerprint
import dev.kestrel.privacy.PrivacyStore
import dev.kestrel.privacy.crypto.AesGcmFieldCipher
import dev.kestrel.privacy.crypto.KeystoreErasableKey
import dev.kestrel.privacy.customizations.CustomizationArchiveStore
import dev.kestrel.privacy.db.KestrelDatabase
import dev.kestrel.privacy.settings.SettingsStore
import dev.kestrel.privacy.settings.StoredSetting
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.FileOutputStream

/**
 * The process-death harness of the routines' conversion (spec 22.5.6; plan 8F, Task 10), in a process of its own,
 * `dev.kestrel:conversion_death` (`app\src\debug\AndroidManifest.xml`), which is an auxiliary process ([ProcessRole]), so
 * that its start builds no graph and opens nothing of the owner's. `ConversionDeathDeviceTest` binds it from Kestrel's main
 * process and calls one phase ([ConversionDeath.Phase]) per process; each phase answers counts and fingerprints only, and
 * the process ends when the test unbinds, so that the next phase starts a new one. It works only on a disposable database
 * under `files/conversion-death/` and on keys of its own alias prefix ([ConversionDeath.KEY_PREFIX]), never on the owner's
 * database or keys; the test deletes both at its end. Release builds do not have it.
 */
class ConversionDeathService : Service() {
    override fun onBind(intent: Intent): IBinder = Phases()

    // The test unbinds once it has the phase's answer; the process ends then, so each phase runs in a process of its own.
    override fun onUnbind(intent: Intent): Boolean {
        Process.killProcess(Process.myPid())
        return false
    }

    private inner class Phases : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != ConversionDeath.RUN) return super.onTransact(code, data, reply, flags)
            if (getCallingUid() != Process.myUid()) throw SecurityException("Only Kestrel's own process runs the harness")
            val phase = ConversionDeath.Phase.of(requireNotNull(data.readString()))
            val dies = data.readInt() == 1
            val answer = runBlocking(Dispatchers.IO) { ConversionDeathHarness(this@ConversionDeathService).run(phase, dies) }
            // The binder's convention: no exception, then the answer; a phase that throws has its exception written instead.
            reply?.writeNoException()
            reply?.writeBundle(Bundle().apply { answer.forEach { (key, value) -> putString(key, value) } })
            return true
        }
    }
}

/** The harness's contract with its device test (plan 8F, Task 10): names, phases and the words of the answers. */
object ConversionDeath {
    /** The harness's process, after the package's name. */
    const val PROCESS_SUFFIX = ":conversion_death"

    /** The one transaction of [ConversionDeathService]'s binder: a phase's word, then 1 when the conversion must die. */
    const val RUN = IBinder.FIRST_CALL_TRANSACTION

    /** Every key of the harness begins so; the test erases them at its end. */
    const val KEY_PREFIX = "kestrel.test.conversion-death."
    const val SETTINGS_KEY = KEY_PREFIX + "settings"
    const val STORE_KEY = KEY_PREFIX + "store"

    private const val DIRECTORY = "conversion-death"
    private const val DATABASE = "conversion-death.db"

    // The state that the dying conversion wrote last before one of its transactions; the routines' is the last one.
    private const val BEFORE = "before.txt"

    /** The phases, each by its fixed word. */
    enum class Phase(val wire: String) {
        /** Writes 1.1.0's four keys (facts, route notes, routines and signatures) into a new disposable database. */
        PREPARE("prepare"),

        /** Runs the production conversion, with the dying rows ([ConversionDeathHarness.DyingRows]) when asked. */
        CONVERT("convert"),

        /** Reopens the disposable database in a new process and answers its state, and the dying conversion's last "before". */
        CHECK("check"),

        /** Answers what this process's start did: its role, whether it built a graph, and the owner's database files it holds open. */
        PROBE("probe"),
        ;

        companion object {
            fun of(wire: String): Phase = entries.first { it.wire == wire }
        }
    }

    /** The words of the answers: counts, fixed words and fingerprints' prefixes only. */
    object Answer {
        const val ROUTINES = "routines"
        const val SIGNATURES = "signatures"
        const val ROUTINES_ROW = "routines-row"
        const val SIGNATURES_ROW = "signatures-row"
        const val CONVERTED = "converted"
        const val MARKERS = "markers"
        const val STORE = "store"
        const val ITEMS = "items"
        const val REVISIONS = "revisions"
        const val USAGES = "usages"
        const val ROLE = "role"
        const val GRAPH = "graph"
        const val OWNER_DATABASE = "owner-database"

        /** The prefix of the dying conversion's last state before a transaction, in the check's answer. */
        const val BEFORE = "before."

        /** A row that is not there. */
        const val ABSENT = "absent"
    }

    fun process(context: Context): String = context.packageName + PROCESS_SUFFIX

    fun directory(context: Context): File = File(context.filesDir, DIRECTORY)

    internal fun database(context: Context): File = File(directory(context), DATABASE)

    internal fun before(context: Context): File = File(directory(context), BEFORE)
}

/** One phase in the harness's process, over the disposable database and the harness's own keys. */
internal class ConversionDeathHarness(private val context: Context) {
    suspend fun run(phase: ConversionDeath.Phase, dies: Boolean): Map<String, String> = when (phase) {
        ConversionDeath.Phase.PREPARE -> opened { prepare(it) }
        ConversionDeath.Phase.CONVERT -> opened { convert(it, dies) }
        ConversionDeath.Phase.CHECK -> opened { check(it) }
        ConversionDeath.Phase.PROBE -> probe()
    }

    private class Opened(val database: KestrelDatabase, val settings: SettingsStore, val rows: CustomizationRows) {
        val store = CustomizationStore(CustomizationContext.Evaluation(STORE_CONTEXT), rows, System::currentTimeMillis, LearningGroupSteps.all)
    }

    private suspend fun opened(block: suspend (Opened) -> Map<String, String>): Map<String, String> {
        val file = ConversionDeath.database(context).also { it.parentFile!!.mkdirs() }
        val database = KestrelDatabase.build(Room.databaseBuilder(context, KestrelDatabase::class.java, file.path))
        try {
            val settings = SettingsStore(database.settingsDao(), AesGcmFieldCipher { KeystoreErasableKey.of(ConversionDeath.SETTINGS_KEY).get() })
            val archive = CustomizationArchiveStore(
                database.customizationDao(),
                PrivacyStore.transactionsOf(database),
                KeystoreErasableKey.of(ConversionDeath.STORE_KEY),
                settings,
            )
            return block(Opened(database, settings, RoomCustomizationRows(archive)))
        } finally {
            database.close()
        }
    }

    private suspend fun prepare(opened: Opened): Map<String, String> {
        check(!ConversionDeath.before(context).exists()) { "The harness's directory holds an earlier run" }
        val settings = opened.settings
        settings.set(LegacyKeys.FACTS, FACTS)
        settings.set(LegacyKeys.ROUTE_NOTES, ROUTE_NOTES)
        settings.set(LegacyKeys.ROUTINES, ROUTINES)
        settings.set(LegacyKeys.SIGNATURES, SIGNATURES)
        return mapOf(
            ConversionDeath.Answer.ROUTINES to ROUTINES.size.toString(),
            ConversionDeath.Answer.SIGNATURES to SIGNATURES.size.toString(),
        ) + oldRows(opened)
    }

    private suspend fun convert(opened: Opened, dies: Boolean): Map<String, String> {
        val rows = if (dies) DyingRows(opened.rows) { write(ConversionDeath.before(context), state(opened)) } else opened.rows
        val report = MemoryConversion(rows, System::currentTimeMillis).run()
        return mapOf(ConversionDeath.Answer.CONVERTED to report.converted.joinToString(",") { it.domain })
    }

    private suspend fun check(opened: Opened): Map<String, String> {
        val before = ConversionDeath.before(context).takeIf { it.exists() }?.let(::read).orEmpty()
        return state(opened) + before.mapKeys { (key, _) -> ConversionDeath.Answer.BEFORE + key }
    }

    // What this process's start did (review round 2, N1): an auxiliary process builds no graph and opens no owner's database.
    private fun probe(): Map<String, String> {
        val owner = "/${context.packageName}/databases/${KestrelDatabase.FILE_NAME}"
        val open = File("/proc/self/fd").listFiles().orEmpty().count { fd -> runCatching { Os.readlink(fd.path) }.getOrNull()?.contains(owner) == true }
        return mapOf(
            ConversionDeath.Answer.ROLE to ProcessRole.of(Application.getProcessName(), context.packageName).name,
            ConversionDeath.Answer.GRAPH to ((context.applicationContext as KestrelApplication).hasGraph).toString(),
            ConversionDeath.Answer.OWNER_DATABASE to open.toString(),
        )
    }

    // The disposable database's state, by counts and fingerprints: the markers' domains, the store's counts, its rows, and
    // the two old routine keys' stored bytes.
    private suspend fun state(opened: Opened): Map<String, String> {
        val markers = when (val read = opened.settings.read(SettingKeys.CUSTOMIZATION_CONVERTED)) {
            StoredSetting.Absent -> ""
            is StoredSetting.Unreadable -> "unreadable"
            is StoredSetting.Value -> read.value.map { it.domain }.sorted().joinToString(",")
        }
        val counts = ConversionState.of(opened.store)
        val (items, revisions, usages) = opened.rows.read { tables -> Triple(tables.itemHeads().size, tables.revisionHeads().size, tables.usages().size) }
        return mapOf(
            ConversionDeath.Answer.MARKERS to markers,
            ConversionDeath.Answer.STORE to with(counts) { listOf(factsEntries, convertedNotes, waiting, convertedItems, routines, signatures) }.joinToString(","),
            ConversionDeath.Answer.ITEMS to items.toString(),
            ConversionDeath.Answer.REVISIONS to revisions.toString(),
            ConversionDeath.Answer.USAGES to usages.toString(),
        ) + oldRows(opened)
    }

    // The fingerprints of the stored bytes of the two old routine keys: equal fingerprints are the same bytes.
    private fun oldRows(opened: Opened): Map<String, String> {
        val dao = opened.database.settingsDao()
        fun row(name: String) = dao.getNow(name)?.payload?.let { Fingerprint.of(it).take(12) } ?: ConversionDeath.Answer.ABSENT
        return mapOf(
            ConversionDeath.Answer.ROUTINES_ROW to row(LegacyKeys.ROUTINES.name),
            ConversionDeath.Answer.SIGNATURES_ROW to row(LegacyKeys.SIGNATURES.name),
        )
    }

    /**
     * The production rows with the harness's one difference: before each of the conversion's transactions, [before] records
     * the committed state, and at the named point inside the routines' transaction, after its last item's write and the
     * signatures' row and before the old keys' deletion and the marker ([LegacyMemory.deleteRoutines]), the process ends.
     */
    class DyingRows(private val rows: CustomizationRows, private val before: suspend () -> Unit) : CustomizationRows by rows {
        override suspend fun <T> converting(block: (CustomizationTables, LegacyMemory) -> T): T {
            before()
            return rows.converting { tables, legacy ->
                block(
                    tables,
                    object : LegacyMemory by legacy {
                        override fun deleteRoutines() {
                            Process.killProcess(Process.myPid())
                            error("The harness's process did not end")
                        }
                    },
                )
            }
        }
    }

    // A state as lines of key=value, written whole and synced, so that it outlives the process's end that follows.
    private fun write(file: File, state: Map<String, String>) {
        FileOutputStream(file).use { out ->
            out.write(state.entries.joinToString("") { (key, value) -> "$key=$value\n" }.encodeToByteArray())
            out.fd.sync()
        }
    }

    private fun read(file: File): Map<String, String> = file.readLines().filter { it.isNotEmpty() }.associate { it.substringBefore('=') to it.substringAfter('=') }

    private companion object {
        // A fixed id of the disposable store's context, in a session id's form; no evaluation session has it, and nothing
        // of the sessions reads it.
        const val STORE_CONTEXT = "conversiondeathharness"

        val FACTS = listOf(
            LegacyFact("kestrel test colour", "blue", LegacyFactKind.FACT, 1),
            LegacyFact("kestrel test shop", "the corner shop", LegacyFactKind.FACT, 2),
            LegacyFact("kestrel test friend", "contact Ana", LegacyFactKind.ALIAS, 3),
        )
        val ROUTE_NOTES = mapOf(
            "dev.kestrel.testapp" to listOf(LegacyRouteNote("dev.kestrel.testapp", "tap \"Chats\"", "1.0", "en-US", proposals = 2, created = 4)),
        )
        val ROUTINES = (1..3).map { n -> Routine("Kestrel death test $n", listOf("kestrel death test $n"), emptyList(), listOf(RoutineStep("back")), n.toLong()) }
        val SIGNATURES = mapOf("kestrel-death-a" to 2, "kestrel-death-b" to 1)
    }
}
