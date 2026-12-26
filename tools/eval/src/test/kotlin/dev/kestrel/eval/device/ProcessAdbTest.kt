package dev.kestrel.eval.device

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64
import kotlin.time.Duration.Companion.seconds

/** adb's command lines, and a program that runs past its time (design D3 of sub-project 6). */
class ProcessAdbTest {
    @Test
    fun shellAndHostCommandsGoToAdbWithTheSerial() {
        val ran = mutableListOf<List<String>>()
        val adb = ProcessAdb("adb.exe", "emulator-5554") { command, _ -> ran.add(command); ShellResult(0, "", "") }

        adb.shell("dumpsys battery", 30.seconds)
        adb.host(listOf("emu", "avd", "name"), 30.seconds)

        assertEquals(listOf(listOf("adb.exe", "-s", "emulator-5554", "shell", "dumpsys battery"), listOf("adb.exe", "-s", "emulator-5554", "emu", "avd", "name")), ran)
    }

    @Test
    fun aDeviceCommandWithDoubleQuotesGoesToAdbAsItIs() {
        val ran = mutableListOf<List<String>>()
        val adb = ProcessAdb("adb.exe", "emulator-5554") { command, _ -> ran.add(command); ShellResult(0, "", "") }

        adb.shell("content call --extra 'text:s:Record \"presentation_fGwr.m4a\" now'", 30.seconds)

        assertEquals(listOf(listOf("adb.exe", "-s", "emulator-5554", "shell", "content call --extra 'text:s:Record \"presentation_fGwr.m4a\" now'")), ran)
    }

    @Test
    fun aProgramGetsEachArgumentAsItIsWithItsDoubleQuotesAndBackslashes() {
        val arguments = listOf(
            "content call --extra 'text:s:Record \"presentation_fGwr.m4a\" using Audio Recorder app\\: now'",
            "\"whole\"",
            "a\\\"b c",
            "two\\\\\" d",
            "end with a backslash\\",
            "plain",
        )
        val command = listOf(java(), "-cp", System.getProperty("java.class.path"), EchoMain::class.java.name) + arguments

        val result = LocalProcesses.run(command, 60.seconds)

        assertEquals(result.err, 0, result.exitCode)
        assertEquals(arguments, result.out.lines().filter { it.isNotEmpty() }.map { String(Base64.getDecoder().decode(it), Charsets.UTF_8) })
    }

    @Test
    fun anArgumentWithADoubleQuoteIsWrittenAsWindowsReadsItBack() {
        assertEquals("\"a\\\"b\"", WindowsCommandLine.argument("a\"b"))
        assertEquals("\"a\\\\\\\"b\"", WindowsCommandLine.argument("a\\\"b"))
        assertEquals("\"\\\"x\\\" y\\\\\"", WindowsCommandLine.argument("\"x\" y\\"))
        assertEquals("\"a\\b \\\"c\\\"\"", WindowsCommandLine.argument("a\\b \"c\""))
    }

    @Test
    fun aProgramRunsAndAnswers() {
        val result = LocalProcesses.run(listOf(java(), "-version"), 60.seconds)

        assertEquals(0, result.exitCode)
        assertTrue(result.err.contains("version"))
    }

    @Test
    fun aProgramThatRunsPastItsTimeIsEnded() {
        val command = listOf(java(), "-cp", System.getProperty("java.class.path"), SleepMain::class.java.name)

        val failure = assertThrows(AdbException::class.java) { LocalProcesses.run(command, 2.seconds) }

        assertTrue(failure.message!!.contains("did not end within 2s"))
    }

    private fun java(): String = ProcessHandle.current().info().command().get()
}

/** A program that only waits, for the test of the timeout. */
object SleepMain {
    @JvmStatic
    fun main(args: Array<String>) {
        Thread.sleep(60_000)
    }
}

/** A program that prints each of its arguments as it got them, in Base64, one on each line. */
object EchoMain {
    @JvmStatic
    fun main(args: Array<String>) {
        args.forEach { println(Base64.getEncoder().encodeToString(it.toByteArray(Charsets.UTF_8))) }
    }
}
