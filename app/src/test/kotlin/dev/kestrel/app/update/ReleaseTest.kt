package dev.kestrel.app.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ReleaseTest {
    private fun file(name: String) = ReleaseFile(name, "https://api.github.com/assets/$name", 10, "0".repeat(64))

    private fun chosen(abis: List<String>, vararg names: String) = ReleaseFiles.choose("1.7.0", names.map(::file), abis)?.name

    @Test
    fun aPhoneGetsTheApkOfItsFirstAbiOrElseTheUniversalOne() {
        val today = arrayOf("kestrel-1.7.0-arm64-v8a.apk", "kestrel-1.7.0.apk")

        assertEquals("kestrel-1.7.0-arm64-v8a.apk", chosen(listOf("arm64-v8a", "armeabi-v7a", "armeabi"), *today))
        assertEquals("kestrel-1.7.0.apk", chosen(listOf("x86_64", "arm64-v8a"), *today))
        assertEquals("kestrel-1.7.0.apk", chosen(listOf("riscv64"), *today))
        assertEquals("kestrel-1.7.0.apk", chosen(emptyList(), *today))
    }

    @Test
    fun aReleaseThatAddsOrDropsAnAbiChangesOnlyWhichFilesItHas() {
        assertEquals("kestrel-1.7.0-x86_64.apk", chosen(listOf("x86_64"), "kestrel-1.7.0.apk", "kestrel-1.7.0-x86_64.apk"))
        assertEquals("kestrel-1.7.0.apk", chosen(listOf("arm64-v8a"), "kestrel-1.7.0.apk"))
        assertNull(chosen(listOf("x86_64"), "kestrel-1.7.0-arm64-v8a.apk"))
        // A file of another version, or a hash file, is no APK of the release.
        assertNull(chosen(listOf("arm64-v8a"), "kestrel-1.6.0-arm64-v8a.apk", "kestrel-1.7.0-arm64-v8a.apk.sha256"))
    }

    // The JVM tests run in the module's folder, `app`.
    @Test
    fun theWorkflowPublishesTheNamesThatTheUpdateLooksFor() {
        val workflow = File("../.github/workflows/release.yml").readText()

        for ((built, abi) in listOf("app-universal-release.apk" to null, "app-arm64-v8a-release.apk" to "arm64-v8a")) {
            val published = ReleaseFiles.name("\$version", abi)
            assertTrue("$built is published as $published", "\"$built $published\"" in workflow)
        }
    }

    private fun asset(name: String, digest: String?) =
        """{"name":"$name","url":"https://api.github.com/assets/1","size":68,"digest":${digest?.let { "\"$it\"" }},"state":"uploaded"}"""

    private fun answer(tag: String, body: String, vararg assets: String) = """{"tag_name":"$tag","draft":false,"body":"$body","assets":[${assets.joinToString()}]}"""

    @Test
    fun gitHubsAnswerGivesTheVersionTheFileAndTheNotes() {
        val body = "Kestrel 1.7.0, in two APKs. When you are not sure, pick kestrel-1.7.0.apk.\\r\\n\\r\\nWhat is new.\\r\\n\\r\\n## Known gaps"
        val digest = "a1".repeat(32)

        val release = readRelease(answer("v1.7.0", body, asset("kestrel-1.7.0-arm64-v8a.apk", "sha256:$digest")), listOf("arm64-v8a"))

        assertEquals(Release("1.7.0", "What is new.\n\n## Known gaps", ReleaseFile("kestrel-1.7.0-arm64-v8a.apk", "https://api.github.com/assets/1", 68, digest)), release)
    }

    @Test
    fun aFileWithoutAHashCountsAsMissingAndAnAnswerWithoutAVersionAsNone() {
        for (digest in listOf(null, "md5:00", "sha256:00")) {
            assertNull(readRelease(answer("v1.7.0", "", asset("kestrel-1.7.0.apk", digest)), listOf("x86_64"))?.file)
        }
        for (text in listOf("", "[]", "<html>", """{"message":"Not Found"}""", answer("nightly", ""))) assertNull(text, readRelease(text, listOf("x86_64")))
    }
}
