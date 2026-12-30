package dev.kestrel.privacy.network

/**
 * Marks a request of Kestrel's own update (design spec, D57 and section 13.1): only such a request may reach the hosts of
 * [UpdateHosts], and it may reach nothing else. The network log records it with [logPath] instead of the real path, because
 * an asset server's path is a signed address that tells the owner nothing.
 */
enum class UpdateTag(val logPath: String) {
    /** The question for the newest release. */
    CHECK(UpdateHosts.CHECK_LOG_PATH),

    /** The download of a release's APK, from GitHub's API to its asset server. */
    DOWNLOAD(UpdateHosts.DOWNLOAD_LOG_PATH),
}

/**
 * GitHub's hosts for Kestrel's update. `audit/rules.txt` names each of them with its reason (`allow-update-host`), which a
 * test compares with this list.
 */
object UpdateHosts {
    /** The paths of the two kinds of an update's requests in the network log, for readers of the log, which make no such request. */
    const val CHECK_LOG_PATH = "/update-check"
    const val DOWNLOAD_LOG_PATH = "/update-download"

    /** The API, which names the newest release and redirects to its files. */
    const val API = "api.github.com"

    /** The asset servers to which the API may redirect. */
    val FILES: Set<String> = setOf("release-assets.githubusercontent.com", "objects.githubusercontent.com")

    fun of(tag: UpdateTag): Set<String> = when (tag) {
        UpdateTag.CHECK -> setOf(API)
        UpdateTag.DOWNLOAD -> FILES + API
    }

    /** Whether the network log keeps a request of the update under [path], for readers of the log, which make no such request. */
    fun isLogPath(path: String): Boolean = UpdateTag.entries.any { it.logPath == path }
}
