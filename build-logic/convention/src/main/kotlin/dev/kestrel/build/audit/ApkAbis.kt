package dev.kestrel.build.audit

/** One APK of a build variant: the ABI of its split, null for the universal APK, its versionCode and its libraries' ABIs. */
data class BuiltApk(val name: String, val splitAbi: String?, val versionCode: Int?, val libAbis: Set<String>)

/**
 * The rules of a variant's APKs ([dev.kestrel.build.KestrelAbis]; design spec, section 17): the variant has its universal
 * APK and one APK for each ABI of `splits`, and no other; the universal APK holds the native libraries of every
 * `supported` ABI and of no other, an APK of one ABI those of its ABI alone; and all of them have one versionCode, so
 * that either installs over the other.
 */
object ApkAbis {
    fun problems(apks: List<BuiltApk>, splits: List<String>, supported: List<String>): List<String> {
        val problems = mutableListOf<String>()
        val kinds = apks.map { it.splitAbi }.toSet()
        if (null !in kinds) problems += "The build has no universal APK."
        splits.filterNot { it in kinds }.forEach { problems += "The build has no APK for $it." }
        apks.filter { it.splitAbi != null && it.splitAbi !in splits }
            .forEach { problems += "${it.name} is an APK for ${it.splitAbi}, which this build type does not have." }
        apks.forEach { apk ->
            val expected = apk.splitAbi?.let { setOf(it) } ?: supported.toSet()
            if (apk.libAbis != expected) {
                problems += "${apk.name} holds ${folders(apk.libAbis)} instead of ${folders(expected)}."
            }
        }
        if (apks.map { it.versionCode }.distinct().size > 1) {
            problems += "The APKs have different versionCodes: " + apks.joinToString { "${it.name} ${it.versionCode}" } + "."
        }
        return problems
    }

    /** The ABIs of the native libraries among an APK's [entries], `lib/<abi>/<library>.so`. */
    fun libAbis(entries: Sequence<String>): Set<String> = entries
        .filter { it.startsWith("lib/") && it.endsWith(".so") }
        .map { it.removePrefix("lib/").substringBefore('/') }
        .toSet()

    private fun folders(abis: Set<String>) = abis.sorted().joinToString { "lib/$it" }
}
