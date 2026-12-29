package dev.kestrel.app.update

import dev.kestrel.commands.text.ByteSize
import dev.kestrel.voice.models.DownloadFailure

/** What Kestrel says of its updates (D57), in words that its voice, its page and its notification share. */
internal object UpdateTexts {
    const val OTHER_BUILD = "This build is updated from the computer."
    const val UP_TO_DATE = "Kestrel is up to date."
    const val RUNS_ALREADY = "I'm already downloading the update."
    const val ALLOW_FIRST = "First let me open Android's installer: on the page About Kestrel, tap Update and then Open Android's page."
    const val NOT_DOWNLOADED = "OK, I didn't download it."
    const val TASK_RUNS = "A task is still open, and the update would end it. Update when it's done."
    private const val NO_ANSWER = "I couldn't check for updates"

    /** The answer to a check: what it found, or why it found nothing, with the release that an earlier check found. */
    fun found(outcome: CheckOutcome, offer: Release?, installed: String): String {
        val file = offer?.file
        val known = when {
            offer == null -> null
            file == null -> noFile(offer.version)
            else -> "${available(offer.version)} It's ${ByteSize.text(file.size)}. Say \"Kestrel, update yourself\" to get it."
        }
        return if (outcome == CheckOutcome.DONE) known ?: "Kestrel $installed is up to date." else listOfNotNull(outcome(outcome), known).joinToString(" ")
    }

    /** Why a check did not work, or null when it did. */
    fun outcome(outcome: CheckOutcome): String? = when (outcome) {
        CheckOutcome.DONE -> null
        CheckOutcome.LIMITED -> "$NO_ANSWER: GitHub takes no more questions from this network for up to an hour."
        CheckOutcome.OFFLINE -> "$NO_ANSWER: I can't reach GitHub."
        CheckOutcome.FAILED -> "$NO_ANSWER: GitHub gave no answer that I can read."
    }

    fun available(version: String) = "Kestrel $version is available."

    fun noFile(version: String) = "Kestrel $version is out, but it has no file for this phone."

    fun meteredQuestion(version: String, size: Long) = "Kestrel $version is ${ByteSize.text(size)}, and this network counts its data. Download it now?"

    fun started(version: String, size: Long, missing: Boolean) =
        if (missing) {
            "I'm downloading Kestrel $version, ${ByteSize.text(size)}. Then Android's installer opens, and you tap Update there."
        } else {
            "Kestrel $version is here. Tap Update in Android's installer."
        }

    fun problem(problem: UpdateProblem): String = when (problem) {
        UpdateProblem.TaskRuns -> TASK_RUNS
        UpdateProblem.InstallerClosed -> "Android asks for your permission once: open its page, turn on the switch for Kestrel, and come back."
        UpdateProblem.Cancelled -> "You stopped the download. Tap Update, and it goes on where it stopped."
        is UpdateProblem.Download -> download(problem.failure)
        is UpdateProblem.Refused -> "The downloaded file ${refusal(problem.problem)}, so I deleted it and installed nothing."
    }

    private fun download(failure: DownloadFailure): String = when (failure) {
        DownloadFailure.NoNetwork -> "The phone has no network connection. Connect it, and tap Update again."
        is DownloadFailure.MeteredNetwork -> "This network counts its data, so I ask first."
        is DownloadFailure.NotEnoughSpace ->
            "The update needs ${ByteSize.text(failure.neededBytes)} of free space, and the phone has ${ByteSize.text(failure.freeBytes)}. Free some space, and tap Update again."
        is DownloadFailure.Server -> "GitHub didn't give me the file (${failure.status}). Try again later."
        is DownloadFailure.Refused -> "GitHub sent me to a server that isn't its own, so I stopped the download."
        is DownloadFailure.Connection -> "The connection broke. Tap Update, and the download goes on where it stopped."
        is DownloadFailure.Storage -> "I couldn't write the file to the phone's storage."
        is DownloadFailure.Damaged -> "The downloaded file isn't the one that GitHub names: its SHA-256 hash differs. I deleted it and installed nothing."
        DownloadFailure.Unexpected -> "The update failed. Tap Update to try again."
    }

    private fun refusal(problem: ApkProblem): String = when (problem) {
        ApkProblem.UNREADABLE -> "is no app that Android can read"
        ApkProblem.OTHER_APP -> "is another app"
        ApkProblem.NOT_NEWER -> "is not newer than this Kestrel"
        ApkProblem.OTHER_SIGNER -> "isn't signed with Kestrel's key"
        ApkProblem.OTHER_PHONE -> "doesn't run on this phone's processor"
    }
}
