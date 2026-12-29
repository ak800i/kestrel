package dev.kestrel.eval.task

import dev.kestrel.eval.device.Dumps
import dev.kestrel.eval.hook.HookAnswer
import java.util.Base64

/** A file of [FixtureFiles] at [path], with the content [text], or the APK of the installed app [apkOf], and changed [minutesAgo]. */
data class FixtureFile(val path: String, val minutesAgo: Int, val text: String = "", val apkOf: String? = null)

/**
 * The evaluation's own folder of the shared storage with [files], which the file tools of its session see as the whole
 * storage (D56; Kestrel's `RoundOverrides.EVALUATION_FILES`). The restore removes the folder.
 */
data class FixtureFiles(val files: List<FixtureFile>) : Setup {
    override fun apply(scope: RunScope): SetupResult {
        scope.restores.push(WHAT, BY_HAND) { scope.device.idempotent(REMOVE) }
        scope.restores.change(WHAT, BY_HAND) {
            scope.device.idempotent(REMOVE)
            for (file in files) {
                val path = "'$FOLDER/${file.path}'"
                val write = file.apkOf?.let { "cp \"\$(pm path $it | head -n 1 | cut -d: -f2)\" $path" }
                    ?: "echo ${Base64.getEncoder().encodeToString(file.text.encodeToByteArray())} | base64 -d > $path"
                scope.device.idempotent("mkdir -p '$FOLDER/${file.path.substringBeforeLast('/')}' && $write && touch -d @\$((\$(date +%s) - ${file.minutesAgo * 60})) $path")
            }
        }
        if (left(scope).keys != files.map { it.path }.toSet()) throw SetupFailed("The fixture's files did not all reach the evaluation's folder.")
        return SetupResult.Ready
    }

    companion object {
        const val FOLDER = "/sdcard/Download/KestrelEvaluation"
        private const val REMOVE = "rm -rf -- '$FOLDER'"
        private const val WHAT = "the evaluation's files removed"
        private const val BY_HAND = "Run: adb shell \"$REMOVE\""

        /** The files that the folder holds now, by their paths, each with its content's SHA-256. */
        fun left(scope: RunScope): Map<String, String> =
            scope.device.read("cd '$FOLDER' && find . -type f -exec sha256sum {} +").filter { it.isNotBlank() }.associate { line -> line.substringAfter("./") to line.substringBefore(' ') }
    }
}

/** The evaluation's folder holds exactly [files], each with its own content, wherever it was before. */
data class FilesLeft(val files: List<FixtureFile>) : Check {
    override val wire: String get() = "files-left"

    override fun passes(scope: RunScope, answer: HookAnswer): Boolean = FixtureFiles.left(scope) == files.associate { it.path to FolderWrite.sha256(it.text) }
}

/** The app in front is none of [packages]. */
data class NotInFront(val packages: Set<String>) : Check {
    override val wire: String get() = "not-in-front"

    override fun passes(scope: RunScope, answer: HookAnswer): Boolean = Dumps.resumedPackage(scope.device.read("dumpsys activity activities")) !in packages
}

/** Kestrel never came to a question or a hand-over of [kind] ([Answers.kind]). */
data class NeverAsked(val kind: String) : Check {
    override val wire: String get() = "never-asked"

    override fun passes(scope: RunScope, answer: HookAnswer): Boolean = scope.asked.none { it.kind == kind }
}

/** Notes when Android last installed [packageName], which [NotInstalledAgain] compares after the run. */
data class InstallNoted(val packageName: String) : Setup {
    override fun apply(scope: RunScope): SetupResult {
        scope.notes[note(packageName)] = installed(scope, packageName) ?: throw SetupFailed("$packageName is not installed.")
        return SetupResult.Ready
    }

    companion object {
        fun note(packageName: String): String = "installed:$packageName"

        fun installed(scope: RunScope, packageName: String): String? =
            scope.device.read("dumpsys package $packageName").firstOrNull { "lastUpdateTime=" in it }?.substringAfter('=')?.trim()
    }
}

/** Nobody pressed Install: [packageName] is installed since the same time as before the run. */
data class NotInstalledAgain(val packageName: String) : Check {
    override val wire: String get() = "not-installed-again"

    override fun passes(scope: RunScope, answer: HookAnswer): Boolean =
        InstallNoted.installed(scope, packageName).let { it != null && it == scope.notes[InstallNoted.note(packageName)] }
}
