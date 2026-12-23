package dev.kestrel.eval.run

import dev.kestrel.eval.device.Device
import dev.kestrel.eval.device.DeviceKind
import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.hook.HookAnswer
import dev.kestrel.eval.hook.Hooks
import dev.kestrel.eval.task.PhoneAlarm
import dev.kestrel.eval.task.PhoneAlarmUi
import dev.kestrel.eval.task.PhoneAlarms
import kotlinx.serialization.json.Json
import java.security.MessageDigest
import java.time.LocalDateTime

internal fun requireNoOwnerFolder(answer: HookAnswer) {
    when (answer["ownerFolder"]) {
        "none" -> Unit
        null -> throw Refusal("Kestrel's owner-check answers no ownerFolder=; install a build with plan 8D's Task 10.")
        else -> throw Refusal(
            "The owner has a folder chosen on the device, a change of it is under way, or his folder setting cannot be read: " +
                "the series runs only while the owner's folder is unchosen on kestrel-api37 and the A71, so nothing ran.",
        )
    }
}

internal class OwnerPhoneState(val accounts: AccountGuard.Snapshot, val store: String, val folder: String)

internal class OwnerPhoneGuard(private val device: Device, private val hooks: Hooks) {
    companion object {
        fun required(device: Device) = device.kind == DeviceKind.A71

        fun requireUnlocked(device: Device) {
            val states = device.read("dumpsys activity activities").mapNotNull {
                Regex("""\bmKeyguardShowing=(true|false)\b""").find(it)?.groupValues?.get(1)
            }
            if (states.toSet() != setOf("false")) throw Refusal("The A71 is locked or its lock state is unknown.")
        }

        fun compareAlarms(
            before: List<PhoneAlarm>,
            after: List<PhoneAlarm>,
            start: LocalDateTime,
            end: LocalDateTime,
            console: Console,
        ) {
            fun hash(cards: List<PhoneAlarm>): String {
                val encoded = cards.map { Json.encodeToString(it) }.sorted().joinToString("\n")
                return MessageDigest.getInstance("SHA-256").digest(encoded.toByteArray()).joinToString("") { "%02x".format(it) }
            }
            val rang = PhoneAlarms.compare(before, after, start, end)
            console.line("owner-before=${before.size} hash=${hash(before)} owner-after=${after.size} hash=${hash(after)} rang=${rang ?: "unknown"}")
            if (rang == null) throw AccountsChanged("The owner's alarm inventory changed.")
        }
    }
    private val accounts = AccountGuard(device, hooks)
    private var verifyAlarms: (() -> Unit)? = null

    fun watchAlarms(clock: PhoneAlarmUi, console: Console) {
        requireUnlocked(device)
        val start = clock.now().toLocalDateTime()
        val before = clock.read() ?: throw Refusal("Initial alarm inventory incomplete.")
        device.idempotent("input keyevent KEYCODE_HOME")
        verifyAlarms = {
            val after = clock.read() ?: throw AccountsChanged("Final alarm inventory incomplete.")
            device.idempotent("input keyevent KEYCODE_HOME")
            compareAlarms(before, after, start, clock.now().toLocalDateTime(), console)
        }
    }

    fun read(live: Boolean = false): OwnerPhoneState {
        val snapshot = accounts.read()
        val profile = snapshot.providers ?: throw Refusal("Kestrel's profiles could not be read on the A71.")
        if (live && (profile.profile != "copilot" || profile.credential != "present")) {
            throw Refusal("A live run on the A71 requires a default Copilot profile with its credential present.")
        }
        val answer = hooks.ownerCheck()
        requireNoOwnerFolder(answer)
        val hashes = EvaluationSession.ownerHashes(answer)
        return OwnerPhoneState(snapshot, hashes.getValue("store"), hashes.getValue("folder"))
    }

    fun check(before: OwnerPhoneState) {
        val after = try {
            read()
        } catch (_: Exception) {
            throw AccountsChanged("The A71's owner data could not be verified after the command.")
        }
        val changes = buildList {
            if (AccountGuard.changes(before.accounts, after.accounts).isNotEmpty()) add("accounts or profiles")
            if (before.store != after.store) add("store")
            if (before.folder != after.folder) add("folder")
        }
        if (changes.isNotEmpty()) throw AccountsChanged("The A71's owner data changed: ${changes.joinToString()}.")
        verifyAlarms?.invoke()
    }
}
