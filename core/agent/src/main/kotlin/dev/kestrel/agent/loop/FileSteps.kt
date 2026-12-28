package dev.kestrel.agent.loop

import dev.kestrel.agent.DataResultText
import dev.kestrel.agent.port.ActionOutcome
import dev.kestrel.agent.port.Apk
import dev.kestrel.agent.port.ApkLookup
import dev.kestrel.agent.port.DataField
import dev.kestrel.agent.port.DataLine
import dev.kestrel.agent.port.DataResult
import dev.kestrel.agent.port.FileItem
import dev.kestrel.agent.port.FileLookup
import dev.kestrel.agent.port.FilePort
import dev.kestrel.agent.port.IntentSpec
import dev.kestrel.agent.port.LaunchShown
import dev.kestrel.agent.tools.ActionMapper
import dev.kestrel.agent.tools.AgentCall
import dev.kestrel.safety.AndroidInstaller
import dev.kestrel.safety.FileFacts
import dev.kestrel.safety.HandOver
import dev.kestrel.safety.Proposal
import dev.kestrel.safety.SafetyCheck
import dev.kestrel.safety.SafetyRule
import dev.kestrel.screen.model.ScreenSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The file tools (D56). The owner can take All-files access back during a round, so each call asks for it anew. A call is
 * read against the files as they are now, before the safety check decides it.
 */
internal class FileSteps(private val run: TaskRun) {
    private val files: FilePort get() = run.ports.data.files

    // The texts that the round read, by their files' numbers, with each file as it was then.
    private val texts = mutableMapOf<String, Kept>()

    private class Kept(val item: FileItem, val text: LongText)

    private sealed interface Prepared {
        /** The call cannot run. */
        class Stop(val done: Done) : Prepared

        /** What the safety check decides, and what runs once it let it. */
        class Step(val proposal: Proposal, val act: suspend () -> Done) : Prepared
    }

    suspend fun run(call: AgentCall.OnFiles): Done {
        while (true) {
            if (run.gate()) return run.paused(call.tool)
            if (!files.allowed()) return failed(call, FilePort.OFF)
            val before = run.fresh()
            val step = when (val prepared = prepare(call)) {
                is Prepared.Stop -> return prepared.done
                is Prepared.Step -> prepared
            }
            return when (val clearance = run.decide(step.proposal, before, call.tool, null)) {
                Clearance.Again -> continue
                is Clearance.Stop -> clearance.done
                is Clearance.Go -> step.act()
            }
        }
    }

    private suspend fun prepare(call: AgentCall.OnFiles): Prepared = when (call) {
        is AgentCall.ListFiles -> Prepared.Step(proposal(call)) { result(call, files.list(call.folder, call.name, call.type, call.sort, call.page)) }
        is AgentCall.ReadFile -> found(call, call.file) { item -> Prepared.Step(proposal(call)) { read(call, item) } }
        is AgentCall.MoveFile -> found(call, call.file) { item ->
            when (val target = files.target(item, call.folder, call.name)) {
                is FileLookup.Failed -> Prepared.Stop(failed(call, target.reason))
                is FileLookup.Found -> Prepared.Step(proposal(call, item, target.item)) { change(call, moved(item, target.item)) { files.move(item, target.item) } }
            }
        }
        is AgentCall.DeleteFile -> found(call, call.file) { item ->
            files.undeletable(item)?.let { Prepared.Stop(failed(call, it)) }
                ?: Prepared.Step(proposal(call, item)) { change(call, "deleted ${shown(item.name)} from ${place(item.folder)}") { files.delete(item) } }
        }
        is AgentCall.OpenFile -> found(call, call.file) { item ->
            when (val opens = files.open(item)) {
                is DataResult.Opens -> proposal(call, item).let { Prepared.Step(it) { open(call, item, opens, it) } }
                else -> Prepared.Stop(result(call, opens))
            }
        }
        is AgentCall.InstallApk -> found(call, call.file) { item ->
            when (val apk = files.apk(item)) {
                is ApkLookup.Failed -> Prepared.Stop(failed(call, apk.reason))
                is ApkLookup.Found -> proposal(call, item).let { Prepared.Step(it) { install(call, item, apk.apk, it) } }
            }
        }
    }

    // What [prepared] makes of the file that [number] names, as it is now.
    private suspend fun found(call: AgentCall.OnFiles, number: String, prepared: suspend (FileItem) -> Prepared): Prepared = when (val found = files.find(number)) {
        is FileLookup.Failed -> Prepared.Stop(failed(call, found.reason))
        is FileLookup.Found -> prepared(found.item)
    }

    // A page of a file's text. The round keeps the text, so a later page is another part of the one that the model read
    // before; when the file changed since, its pages no longer fit together, and the model starts over.
    private suspend fun read(call: AgentCall.ReadFile, item: FileItem): Done {
        val kept = texts[call.file]
        if (kept != null && !kept.item.sameContent(item)) {
            texts -= call.file
            if (call.page > 1) return failed(call, CHANGED_TEXT)
        }
        val text = texts[call.file]?.text ?: when (val result = files.read(item)) {
            is DataResult.Text -> withContext(Dispatchers.Default) { LongText(result, run.redactor, run.quoting) }.also { texts[call.file] = Kept(item, it) }
            else -> return result(call, result)
        }
        val page = withContext(Dispatchers.Default) { text.page(call.page, call.tool) } ?: return failed(call, text.lastPage)
        return Done(call.tool, Outcome.DataOk(1), detail = detail(call), data = page)
    }

    private fun proposal(call: AgentCall.OnFiles, item: FileItem? = null, target: FileItem? = item): Proposal =
        ActionMapper.proposal(call, run.observation.table, run.observation.appLabel)
            .copy(file = if (item == null || target == null) null else FileFacts(item.name, item.folder, item.isFolder, item.size, target.folder, target.name))

    // Opens [item] in the app that the call names, or in the one that Android resolves; Android asks when there are several.
    private suspend fun open(call: AgentCall.OpenFile, item: FileItem, opens: DataResult.Opens, proposal: Proposal): Done {
        val app = when (val opener = call.app?.let { run.launches.opener(it, opens.intent, "this file") }) {
            null -> if (run.ports.screen.handlers(opens.intent).isEmpty()) return failed(call, "no app on this phone opens this kind of file") else null
            is Launches.Opener.Found -> opener.packageName
            is Launches.Opener.Missing -> return failed(call, opener.reason)
        }
        return when (val shown = show(call, opens.intent.copy(packageName = app), proposal)) {
            is Shown.Not -> shown.done
            is Shown.At -> {
                run.ledger.add("opened ${shown(item.name)}")
                result(call, DataResult.Ok(listOf(DataLine(opens.done, emptyList()))), shown.screen)
            }
        }
    }

    // Opens Android's installer and hands over to the owner, who alone taps Install, in every mode (spec 12.3). Afterwards
    // Kestrel asks Android what is installed. The installer is one whose screens the safety check guards, never another app
    // that takes APKs.
    private suspend fun install(call: AgentCall.InstallApk, item: FileItem, apk: Apk, proposal: Proposal): Done {
        val installer = run.ports.screen.handlers(apk.installer).firstOrNull { it in AndroidInstaller.PACKAGES } ?: return failed(call, NO_INSTALLER)
        when (val shown = show(call, apk.installer.copy(packageName = installer), proposal)) {
            is Shown.Not -> return shown.done
            is Shown.At -> if (!shown.arrived) return failed(call, "Android's installer did not come to the front")
        }
        run.ledger.add("opened Android's installer for ${shown(item.name)}")
        val file = requireNotNull(proposal.file)
        run.handOverStep(HandOver.installer(apk.app, apk.version, apk.packageName, apk.installed?.version, file), category = null, SafetyRule.PROTECTED)
        val now = files.installed(apk.packageName)
        val installed = now != null && now.code == apk.code && now.updated != apk.installed?.updated
        if (installed) run.ledger.add("the owner installed ${shown(apk.app)} ${shown(apk.version)}")
        val words = when {
            installed -> "the app is installed"
            now != null -> "the app of this file was not installed; the phone still has the version below"
            else -> "Kestrel sees no such app on the phone: it was not installed, or Android does not show it to Kestrel"
        }
        val fields = listOfNotNull(DataField("app", apk.app), DataField("package", apk.packageName), now?.let { DataField("version", it.version) })
        return result(call, DataResult.Ok(listOf(DataLine(words, fields))), run.fresh())
    }

    private sealed interface Shown {
        class Not(val done: Done) : Shown

        /** [arrived] says whether the app came to the front within the wait. */
        class At(val screen: ScreenSnapshot, val arrived: Boolean) : Shown
    }

    // Opens [intent] through the launch check and waits for its app, as every tool that opens an app does.
    private suspend fun show(call: AgentCall.OnFiles, intent: IntentSpec, proposal: Proposal): Shown {
        val launch = when (val checked = run.launches.intent(intent)) {
            is Launches.Launch.Stop -> return Shown.Not(Done(call.tool, checked.outcome, detail = detail(call)))
            is Launches.Launch.Go -> checked.launch
        }
        val before = run.fresh()
        val opened = run.launches.open(launch)
        if (!opened.done) return Shown.Not(failed(call, opened.reason ?: DataSteps.NOT_OPENED))
        val shown = run.ports.screen.waitForOpened(launch.target, ScreenSteps.FRONT_WAIT_MILLIS, before)
        val after = run.fresh()
        run.safety = SafetyCheck.afterAction(proposal, before, after, run.safety)
        return Shown.At(after, arrived = shown != LaunchShown.NOT_SHOWN)
    }

    // Runs [change], which the owner agreed to or his mode allows; the ledger's [line] and so the report name it.
    private suspend fun change(call: AgentCall.OnFiles, line: String, change: suspend () -> DataResult): Done {
        lateinit var result: DataResult
        run.acting(changes = true) {
            result = change()
            ActionOutcome(done = result is DataResult.Ok)
        }
        if (result is DataResult.Ok) run.ledger.add(line)
        return result(call, result)
    }

    private fun moved(item: FileItem, target: FileItem): String =
        if (item.folder == target.folder) "renamed ${shown(item.name)} to ${shown(target.name)}" else "moved ${shown(item.name)} to ${place(target.folder)}${if (item.name == target.name) "" else " as ${shown(target.name)}"}"

    private fun place(folder: String): String = if (folder.isEmpty()) "the top folder" else shown(folder)

    // A name as the model saw it, without datamarking's marks, which the ledger and so the record keep.
    private fun shown(name: String): String = run.redactor.redact(run.quoting.clean(name))

    private fun result(call: AgentCall.OnFiles, result: DataResult, after: ScreenSnapshot? = null): Done = when (result) {
        is DataResult.Ok -> Done(
            call.tool, if (result.lines.isEmpty()) Outcome.DataEmpty else Outcome.DataOk(result.lines.size), detail = detail(call),
            data = DataResultText.of(result, run.redactor, run.quoting), after = after,
        )
        is DataResult.Failed -> failed(call, result.reason)
        else -> failed(call, "this is no result of a file tool")
    }

    private fun failed(call: AgentCall.OnFiles, reason: String) = Done(call.tool, Outcome.Failed(reason), detail = detail(call))

    /** The short argument text of a step, which its result line and summary name (D6); already redacted. */
    private fun detail(call: AgentCall.OnFiles): String? = when (call) {
        is AgentCall.ListFiles -> listOfNotNull(
            call.folder?.let { run.redactor.redact(it) }, call.name?.let { "named ${run.redactor.redact(it)}" }, call.type?.wire, "page ${call.page}".takeIf { call.page != 1 },
        ).joinToString(", ").ifEmpty { null }
        is AgentCall.ReadFile -> listOfNotNull(call.file, "page ${call.page}".takeIf { call.page != 1 }).joinToString(", ")
        is AgentCall.OpenFile -> call.file
        is AgentCall.MoveFile -> call.file
        is AgentCall.DeleteFile -> call.file
        is AgentCall.InstallApk -> call.file
    }

    override fun toString(): String = "FileSteps(texts=${texts.size})"

    private companion object {
        const val NO_INSTALLER = "this phone has no installer of Android's that Kestrel knows"
        const val CHANGED_TEXT = "the file changed since you read it; read it again from page 1"
    }
}
