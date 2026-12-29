package dev.kestrel.app

private val BLOCK_COMMENT = Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL)
private val LINE_COMMENT = Regex("""//[^\n]*""")

/**
 * [source] without its comments, for a test that searches the sources for a call: block comments first, KDoc among them,
 * then line comments, so that a comment's mention of the call is no call.
 */
internal fun withoutComments(source: String): String = source.replace(BLOCK_COMMENT, "").replace(LINE_COMMENT, "")
