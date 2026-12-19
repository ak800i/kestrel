package dev.kestrel.eval.run

import dev.kestrel.eval.device.Device
import dev.kestrel.eval.device.Refusal
import dev.kestrel.eval.hook.HookAnswer
import dev.kestrel.eval.hook.Hooks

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

internal class OwnerPhoneGuard(device: Device, private val hooks: Hooks) {
    companion object {
        fun required(device: Device) = device.kind == dev.kestrel.eval.device.DeviceKind.A71
    }
    private val accounts = AccountGuard(device, hooks)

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
    }
}
