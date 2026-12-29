package dev.kestrel.app.update

import org.junit.Assert.assertEquals
import org.junit.Test

class ApkCheckTest {
    private val installed = ApkFacts("dev.kestrel", 160, setOf("release"), setOf("arm64-v8a", "x86_64"))
    private val update = ApkFacts("dev.kestrel", 170, setOf("release"), setOf("arm64-v8a"))

    private fun problem(apk: ApkFacts?, abis: List<String> = listOf("arm64-v8a", "armeabi-v7a")) = ApkCheck.problem(apk, installed, abis)

    @Test
    fun aNewerKestrelByTheSameSignerPasses() {
        assertEquals(null, problem(update))
        assertEquals(null, problem(update, listOf("x86_64", "arm64-v8a")))
    }

    @Test
    fun anythingElseIsRefusedWithItsReason() {
        val refused = mapOf(
            null to ApkProblem.UNREADABLE,
            update.copy(packageName = "dev.kestrel.other") to ApkProblem.OTHER_APP,
            update.copy(signers = setOf("debug")) to ApkProblem.OTHER_SIGNER,
            update.copy(signers = setOf("release", "debug")) to ApkProblem.OTHER_SIGNER,
            update.copy(signers = emptySet()) to ApkProblem.OTHER_SIGNER,
            update.copy(code = 160) to ApkProblem.NOT_NEWER,
            update.copy(code = 150) to ApkProblem.NOT_NEWER,
            update.copy(abis = setOf("x86_64")) to ApkProblem.OTHER_PHONE,
        )

        for ((apk, problem) in refused) assertEquals(problem, problem(apk))
    }

    // An APK whose signature Android does not give is refused also beside an installed one without a known signer.
    @Test
    fun twoUnknownSignersAreNotTheSame() {
        assertEquals(ApkProblem.OTHER_SIGNER, ApkCheck.problem(update.copy(signers = emptySet()), installed.copy(signers = emptySet()), listOf("arm64-v8a")))
    }
}
