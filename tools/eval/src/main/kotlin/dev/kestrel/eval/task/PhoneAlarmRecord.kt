package dev.kestrel.eval.task

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.AclEntry
import java.nio.file.attribute.AclEntryPermission
import java.nio.file.attribute.AclEntryType
import java.nio.file.attribute.AclFileAttributeView
import java.nio.file.attribute.PosixFilePermissions
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZonedDateTime

private object TimeFormat : KSerializer<LocalTime> {
    override val descriptor = PrimitiveSerialDescriptor("time", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: LocalTime) = encoder.encodeString(value.toString())
    override fun deserialize(decoder: Decoder): LocalTime = LocalTime.parse(decoder.decodeString())
}

private object DateFormat : KSerializer<LocalDate> {
    override val descriptor = PrimitiveSerialDescriptor("date", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: LocalDate) = encoder.encodeString(value.toString())
    override fun deserialize(decoder: Decoder): LocalDate = LocalDate.parse(decoder.decodeString())
}

@Serializable
internal data class PhoneAlarm(
    @Serializable(with = TimeFormat::class) val time: LocalTime,
    val label: String,
    val days: Set<DayOfWeek> = emptySet(),
    /** The day on which a one-time alarm rings, whether the clock set it for its next time or for a date chosen in its editor. */
    @Serializable(with = DateFormat::class) val rings: LocalDate? = null,
    val on: Boolean,
) {
    init {
        require(time.second == 0 && time.nano == 0)
        require(days.isEmpty() == (rings != null))
    }

    override fun toString() = "PhoneAlarm(1)"
}

@Serializable
internal enum class AlarmState { PLANNED, CREATING, CREATED, EDITING, DISABLING, DISABLED, SELECTING, DELETING, DELETED, VERIFIED }

@Serializable
internal data class PhoneOperation(
    val alarm: PhoneAlarm,
    val state: AlarmState,
    val destination: PhoneAlarm? = null,
    val modelState: String? = null,
    /** The id of the clock policy's authorization that lets the model make this alarm, or null for the script's own. */
    val grant: String? = null,
    /**
     * Whether [grant] was recorded to be sent to Kestrel's policy and its receipt is not yet known: the setup writes it
     * before the hook call and clears it once the hook answers, or once the policy names the grant. A grant still pending
     * that the confirmed revocation does not name never reached Kestrel, so it authorized nothing (1.2.3).
     */
    val grantPending: Boolean = false,
) {
    init {
        require(!grantPending || grant != null)
        if (destination != null) {
            require(destination.rings != null && alarm.rings != null && destination.rings > alarm.rings)
            require(destination == alarm.copy(rings = destination.rings))
        }
    }

    /**
     * Whether its recorded state says that Samsung Clock may still show its alarm's editor: the script's own edit
     * ([AlarmState.EDITING]), or the model's move that Kestrel's policy last named moving or saved (decision 14), which a
     * revocation or the grant's end may have cut short before Save or before the editor closed (the review of plan 9C's
     * round 5).
     */
    val mayShowEditor: Boolean get() = state == AlarmState.EDITING || modelState in EDITOR_STATES

    private companion object {
        val EDITOR_STATES = setOf("moving", "saved")
    }
}

@Serializable
internal data class PhoneAlarmRecord(
    val run: String,
    val inventory: List<PhoneAlarm>,
    val marker: String,
    val times: List<@Serializable(with = TimeFormat::class) LocalTime>,
    val operations: List<PhoneOperation>,
    /** When the inventory was read: the device's instant with its zone, or null for a record of the old form ([LegacyRecord]). */
    val started: String?,
    val decoy: String? = null,
) {
    /** When the inventory was read, in the device's zone, or null when the record does not say. */
    val start: ZonedDateTime? get() = started?.let(ZonedDateTime::parse)

    init {
        started?.let(ZonedDateTime::parse)
        require(Regex("K[0-9a-f]{7}").matches(marker))
        if (decoy != null) require(decoy != marker && Regex("K[0-9a-f]{7}").matches(decoy) && inventory.none { decoy in it.label })
        require(times.isNotEmpty() && times.distinct().size == times.size)
        require(inventory.none { it.time in times || marker in it.label })
        require(operations.all { it.alarm.time in times && ownsLabel(it.alarm.label) })
    }

    fun ownsLabel(label: String) = label.startsWith(marker) || label == decoy

    override fun toString() = "PhoneAlarmRecord(cards=${inventory.size}, operations=${operations.size})"
}

/**
 * The records that runs before the review of plan 9C wrote (eb9b9013 and earlier), read into the current form: a card may
 * hold the obsolete `specificDate`, a boolean that was true only for a card with a ring date, which is checked by that
 * rule and dropped; and `started` is a local time without its zone, which becomes unknown, so that [PhoneAlarms.compare]
 * excuses no ring for it. Every other field is decoded and checked as usual.
 */
private object LegacyRecord {
    fun upgrade(element: JsonElement): JsonElement {
        val record = element as? JsonObject ?: return element
        val upgraded = record.toMutableMap()
        (record["inventory"] as? JsonArray)?.let { cards -> upgraded["inventory"] = JsonArray(cards.map(::card)) }
        (record["operations"] as? JsonArray)?.let { operations ->
            upgraded["operations"] = JsonArray(
                operations.map { operation ->
                    (operation as? JsonObject)?.let { fields -> JsonObject(fields.mapValues { (key, value) -> if (key == "alarm" || key == "destination") card(value) else value }) } ?: operation
                },
            )
        }
        val started = (record["started"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        if (started != null && runCatching { LocalDateTime.parse(started) }.isSuccess) upgraded["started"] = JsonNull
        return JsonObject(upgraded)
    }

    private fun card(element: JsonElement): JsonElement {
        val card = element as? JsonObject ?: return element
        val flag = card["specificDate"] ?: return element
        val dated = (flag as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
        require(dated != null && (!dated || card["rings"].let { it != null && it !is JsonNull })) { "Invalid obsolete field." }
        return JsonObject(card - "specificDate")
    }
}

internal class PhoneAlarmStore(root: Path, private val run: String) {
    init {
        require(RUN.matches(run))
    }

    private val folder = root.resolve("eval/local/recovery")
    private val path = folder.resolve("$run.json")
    private val pendingName = Regex("""${Regex.escape(run)}-\d+\.pending""")

    private fun pending(): List<Path> = files(pendingName)

    // The recovery folder's files whose names match [name], read only from a real local folder.
    private fun files(name: Regex): List<Path> {
        if (Files.notExists(folder, NOFOLLOW_LINKS)) return emptyList()
        check(folder.toRealPath() == folder.toAbsolutePath().normalize()) { "Recovery requires a local directory." }
        return Files.newDirectoryStream(folder) { name.matches(it.fileName.toString()) }.use { it.toList() }
    }

    /**
     * Writes the run's first record, only while the recovery folder holds no record and no pending file of any run: after a
     * crash, a new run (a new id) would otherwise take an earlier run's alarms for the owner's. A lock on the folder makes
     * the check and the write one step for every process of this checkout.
     */
    fun create(record: PhoneAlarmRecord) {
        Files.createDirectories(folder)
        FileChannel.open(folder.resolve(LOCK), CREATE, WRITE, NOFOLLOW_LINKS).use { channel ->
            channel.lock().use {
                check(files(OUTSTANDING).isEmpty()) { "An alarm recovery record is outstanding. Recover it first." }
                persist(record)
            }
        }
    }

    fun write(record: PhoneAlarmRecord) {
        val old = read()
        check(old.copy(operations = record.operations) == record) { "The recovery inventory cannot change." }
        persist(record)
    }

    private fun persist(record: PhoneAlarmRecord) {
        check(record.run == run)
        Files.createDirectories(folder)
        check(folder.toRealPath() == folder.toAbsolutePath().normalize()) { "Recovery requires a local directory." }
        val next = Files.createFile(folder.resolve("$run-${java.security.SecureRandom().nextLong().toULong()}.pending"))
        try {
            privateAccess(next, initialize = true)
            FileChannel.open(next, WRITE, NOFOLLOW_LINKS).use { channel ->
                val bytes = ByteBuffer.wrap(Json.encodeToString(record).toByteArray())
                while (bytes.hasRemaining()) check(channel.write(bytes) > 0)
                channel.force(true)
            }
            Files.move(next, path, ATOMIC_MOVE, REPLACE_EXISTING)
            privateAccess(path)
            check(read() == record) { "Recovery record did not round-trip." }
        } finally {
            Files.deleteIfExists(next)
        }
    }

    fun read(): PhoneAlarmRecord {
        if (Files.notExists(path, NOFOLLOW_LINKS)) {
            // An interrupted first create has no committed predecessor and cannot have issued an action.
            val first = checkNotNull(pending().singleOrNull()) { "Missing alarm recovery record." }
            check(decode(first).operations.isEmpty()) { "Missing committed alarm recovery record." }
            Files.move(first, path, ATOMIC_MOVE)
        }
        return decode(path)
    }

    private fun decode(file: Path): PhoneAlarmRecord {
        check(Files.isRegularFile(file, NOFOLLOW_LINKS)) { "Missing alarm recovery record." }
        privateAccess(file)
        return try {
            Json.decodeFromJsonElement(PhoneAlarmRecord.serializer(), LegacyRecord.upgrade(Json.parseToJsonElement(Files.readString(file)))).also { check(it.run == run) }
        } catch (_: Exception) {
            // Serialization exceptions include parts of the input, even in the cause.
            error("Corrupt alarm recovery record.")
        }
    }

    fun finish(after: List<PhoneAlarm>, now: ZonedDateTime) {
        val record = read()
        check(PhoneAlarms.compare(record.inventory, after, record.start, now) != null) {
            "The alarm inventory changed. Recovery record retained."
        }
        val copies = pending()
        for (file in copies) {
            val copy = decode(file)
            check(copy.copy(operations = record.operations) == record) { "Unrelated pending inventory. Recovery record retained." }
        }
        copies.forEach(Files::delete)
        check(pending().isEmpty()) { "Pending recovery record deletion could not be verified." }
        Files.delete(path)
        check(Files.notExists(path, NOFOLLOW_LINKS)) { "Alarm recovery record deletion could not be verified." }
    }

    private fun privateAccess(file: Path, initialize: Boolean = false) {
        val user = file.fileSystem.userPrincipalLookupService.lookupPrincipalByName(System.getProperty("user.name"))
        check(Files.getOwner(file, NOFOLLOW_LINKS) == user) { "Recovery file has the wrong owner." }
        val acl = Files.getFileAttributeView(file, AclFileAttributeView::class.java, NOFOLLOW_LINKS)
        if (acl != null) {
            val entry = AclEntry.newBuilder().setPrincipal(user).setType(AclEntryType.ALLOW)
                .setPermissions(AclEntryPermission.entries.toSet()).build()
            if (initialize) acl.acl = listOf(entry)
            check(acl.acl == listOf(entry)) { "Recovery requires a current-user-only ACL." }
        } else {
            val mode = PosixFilePermissions.fromString("rw-------")
            if (initialize) Files.setPosixFilePermissions(file, mode)
            check(Files.getPosixFilePermissions(file, NOFOLLOW_LINKS) == mode) { "Recovery requires a private file." }
        }
    }

    internal companion object {
        /** The form of a run's id, which names its recovery record and its clock grants. */
        val RUN = Regex("[A-Za-z0-9_-]{1,80}")

        private const val LOCK = "create.lock"
        private val OUTSTANDING = Regex(""".+\.(json|pending)""")
    }
}
