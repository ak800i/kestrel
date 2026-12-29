package dev.kestrel.app.update

/** A version of Kestrel's releases, such as 1.10.0, which compares number by number: 1.10 comes after 1.9, and 1.6 is 1.6.0. */
internal class AppVersion private constructor(private val numbers: List<Int>) : Comparable<AppVersion> {
    override fun compareTo(other: AppVersion): Int =
        (0 until maxOf(numbers.size, other.numbers.size)).map { at(it).compareTo(other.at(it)) }.firstOrNull { it != 0 } ?: 0

    private fun at(index: Int) = numbers.getOrElse(index) { 0 }

    override fun toString(): String = numbers.joinToString(".")

    companion object {
        private val FORM = Regex("\\d{1,9}(\\.\\d{1,9})*")

        /** [text] as a version, or null when it is none, such as a pre-release's "1.7.0-rc.1". */
        fun of(text: String): AppVersion? = text.takeIf(FORM::matches)?.let { version -> AppVersion(version.split('.').map(String::toInt)) }
    }
}
