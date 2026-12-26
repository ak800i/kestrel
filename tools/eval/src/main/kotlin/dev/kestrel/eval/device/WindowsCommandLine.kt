package dev.kestrel.eval.device

/**
 * A program's argument as Windows hands it over. Windows gives a program one command line, which the program splits into
 * its arguments by the rules of `CommandLineToArgvW` and the C runtime (adb, java and pwsh do): a double quote toggles
 * quoting, `\"` is a quote in the text, and backslashes are literal except right before a quote. Java's process builder
 * puts an argument with spaces in quotes but leaves a quote inside it as it is, so the program reads another text; an
 * argument that already starts and ends with a quote it passes as it is. [argument] writes that form.
 */
object WindowsCommandLine {
    private val windows = System.getProperty("os.name").orEmpty().startsWith("Windows")

    /**
     * [command] as the arguments that make each program read its own arguments as [command] holds them: on Windows each
     * argument after the program that holds a double quote in [argument]'s form, elsewhere, where a program gets its
     * arguments one by one, [command] itself.
     */
    fun arguments(command: List<String>): List<String> =
        if (!windows) command else command.take(1) + command.drop(1).map { if ('"' in it) argument(it) else it }

    /** [value] in double quotes, each quote in it as `\"`, and each run of backslashes before a quote or the end doubled. */
    fun argument(value: String): String {
        val text = StringBuilder("\"")
        var backslashes = 0
        for (c in value) {
            when (c) {
                '\\' -> backslashes++
                '"' -> {
                    text.append("\\".repeat(backslashes * 2 + 1)).append('"')
                    backslashes = 0
                }
                else -> {
                    text.append("\\".repeat(backslashes)).append(c)
                    backslashes = 0
                }
            }
        }
        return text.append("\\".repeat(backslashes * 2)).append('"').toString()
    }
}
