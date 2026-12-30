package dev.kestrel.build.audit

import org.gradle.api.GradleException
import org.gradle.testfixtures.ProjectBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import java.io.File

/** The task's split of findings into violations and the exceptions of `audit/rules.txt`, which hold for one module only. */
class ScanNetworkApisTaskTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val gateway = "dev/kestrel/privacy/network/Gateway"
    private val other = "dev/kestrel/privacy/Other"
    private val tag = "dev/kestrel/privacy/network/ModelDownloadTag"
    private val download = "dev/kestrel/app/download/GatewayDownloaderKt"
    private val pageReader = "dev/kestrel/privacy/web/PageRenderer"

    /** A class whose one method, "open", has the body [code]. The scanner only reads it, so it need not verify. */
    private fun classWith(internalName: String, code: MethodVisitor.() -> Unit): ByteArray {
        val writer = ClassWriter(0)
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, internalName, null, "java/lang/Object", null)
        writer.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "open", "()Ljava/lang/Object;", null, null).apply {
            visitCode()
            code()
            visitInsn(Opcodes.ARETURN)
            visitMaxs(1, 0)
            visitEnd()
        }
        writer.visitEnd()
        return writer.toByteArray()
    }

    private fun classUsingASocket(internalName: String): ByteArray = classWith(internalName) { visitTypeInsn(Opcodes.NEW, "java/net/Socket") }

    private fun classUsingAWebView(internalName: String): ByteArray =
        classWith(internalName) { visitTypeInsn(Opcodes.NEW, "android/webkit/WebView") }

    /** A class that reads the model download's tag, as `request.tag(ModelDownloadTag::class.java, ModelDownloadTag)` does. */
    private fun classUsingTheTag(internalName: String): ByteArray =
        classWith(internalName) { visitFieldInsn(Opcodes.GETSTATIC, tag, "INSTANCE", "L$tag;") }

    /** Runs the task over [classes] as the module [modulePath]: the task's failure, if any, and its report. */
    private fun scan(modulePath: String, vararg classes: String): Pair<GradleException?, String> =
        scanClasses(modulePath, classes.associateWith(::classUsingASocket))

    private fun scanClasses(modulePath: String, classes: Map<String, ByteArray>): Pair<GradleException?, String> {
        val classDirectory = temporary.newFolder()
        for ((name, bytes) in classes) {
            File(classDirectory, "$name.class").apply { parentFile.mkdirs() }.writeBytes(bytes)
        }
        val rules = temporary.newFile().apply {
            writeText(
                "allow-network-class :core:privacy dev/kestrel/privacy/network/ The gateway\n" +
                    "allow-model-download-tag :core:privacy dev/kestrel/privacy/network/ The gateway\n" +
                    "allow-model-download-tag :app $download The model download\n" +
                    "allow-update-tag :app dev/kestrel/app/update/GatewayUpdatesKt The update\n" +
                    "allow-web-view :core:privacy dev/kestrel/privacy/web/ The hidden page reader\n",
            )
        }
        val report = File(temporary.newFolder(), "network-apis.txt")
        val project = ProjectBuilder.builder().withProjectDir(temporary.newFolder()).build()
        val task = project.tasks.register("scan", ScanNetworkApisTask::class.java) {
            extraClassDirectories.from(classDirectory)
            rulesFile.set(rules)
            this.modulePath.set(modulePath)
            this.report.set(report)
        }.get()
        val failure = try {
            task.scan()
            null
        } catch (e: GradleException) {
            e
        }
        return failure to report.readText()
    }

    @Test
    fun exceptedClassesAreListedApartAndOnlyTheOthersFailTheBuild() {
        val (failure, report) = scan(":core:privacy", gateway, other)

        assertEquals("$other.open uses java/net/Socket", failure?.message?.substringAfter("\n"))
        assertEquals(
            "Violations:\n$other.open uses java/net/Socket\n\nAllowed by audit/rules.txt:\n$gateway.open uses java/net/Socket\n",
            report,
        )
    }

    @Test
    fun theGatewaysPackageIsExemptOnlyInItsOwnModule() {
        assertEquals(
            null to "No network API use outside the exceptions.\n\nAllowed by audit/rules.txt:\n$gateway.open uses java/net/Socket\n",
            scan(":core:privacy", gateway),
        )

        val (failure, report) = scan(":core:providers", gateway)

        assertEquals("$gateway.open uses java/net/Socket", failure?.message?.substringAfter("\n"))
        assertEquals("Violations:\n$gateway.open uses java/net/Socket\n", report)
    }

    @Test
    fun onlyTheClassesThatTheRulesNameMayUseTheModelDownloadTag() {
        val graph = "dev/kestrel/app/AppGraph"
        val (failure, report) = scanClasses(":app", mapOf(download to classUsingTheTag(download), graph to classUsingTheTag(graph)))

        assertEquals("$graph.open uses $tag.INSTANCE", failure?.message?.substringAfter("\n"))
        assertEquals(
            "No network API use outside the exceptions.\n\n" +
                "The model download's tag is used outside the exceptions:\n$graph.open uses $tag.INSTANCE\n\n" +
                "The model download's tag, allowed by audit/rules.txt:\n$download.open uses $tag.INSTANCE\n",
            report,
        )
        assertEquals(null, scanClasses(":core:privacy", mapOf("$tag\$User" to classUsingTheTag("$tag\$User"))).first)
        // A rule holds in its own module only.
        assertEquals(
            "$download.open uses $tag.INSTANCE",
            scanClasses(":core:voice", mapOf(download to classUsingTheTag(download))).first?.message?.substringAfter("\n"),
        )
    }

    @Test
    fun onlyTheClassesThatTheRulesNameMayUseTheUpdatesTag() {
        val updateTag = "dev/kestrel/privacy/network/UpdateTag"
        val updates = "dev/kestrel/app/update/GatewayUpdatesKt"
        fun using(name: String) = classWith(name) { visitFieldInsn(Opcodes.GETSTATIC, updateTag, "CHECK", "L$updateTag;") }

        val (failure, report) = scanClasses(":app", mapOf(updates to using(updates), download to using(download)))

        assertEquals("$download.open uses $updateTag.CHECK", failure?.message?.substringAfter("\n"))
        assertTrue(report.contains("The update's tag, allowed by audit/rules.txt:\n$updates.open uses $updateTag.CHECK\n"))
    }

    // D56: Kestrel opens Android's installer and never installs by itself, so no rule can allow a session.
    @Test
    fun noClassMayUseAnInstallSession() {
        val installer = "android/content/pm/PackageInstaller"
        for (name in listOf(gateway, download, pageReader)) {
            val bytes = classWith(name) { visitMethodInsn(Opcodes.INVOKEVIRTUAL, "android/content/pm/PackageManager", "getPackageInstaller", "()L$installer;", false) }

            val (failure, report) = scanClasses(":core:privacy", mapOf(name to bytes))

            assertEquals("$name.open uses android/content/pm/PackageManager.getPackageInstaller", failure?.message?.substringAfter("\n"))
            assertEquals("No network API use outside the exceptions.\n\nAn install session is used outside the exceptions:\n$name.open uses android/content/pm/PackageManager.getPackageInstaller\n", report)
        }
    }

    // Section 8.11: the owner's consent is for the phone's sound alone.
    @Test
    fun noClassMayTakeTheScreensPicture() {
        val projection = "android/media/projection/MediaProjection"
        val capture = "dev/kestrel/voice/listen/PlaybackCapture"
        fun using(method: String, descriptor: String) = classWith(capture) { visitMethodInsn(Opcodes.INVOKEVIRTUAL, projection, method, descriptor, false) }

        val display = "(Ljava/lang/String;IIIILandroid/view/Surface;Landroid/hardware/display/VirtualDisplay\$Callback;Landroid/os/Handler;)Landroid/hardware/display/VirtualDisplay;"
        assertEquals(
            "$capture.open uses $projection.createVirtualDisplay",
            scanClasses(":core:voice", mapOf(capture to using("createVirtualDisplay", display))).first?.message?.substringAfter("\n"),
        )
        assertEquals("the sound is allowed", null, scanClasses(":core:voice", mapOf(capture to using("stop", "()V"))).first)
    }

    // The gateway's own package may open sockets, but no WebView, whose loads would go past the gateway.
    @Test
    fun onlyThePageReadersPackageMayUseAWebView() {
        val (failure, report) = scanClasses(
            ":core:privacy",
            mapOf(pageReader to classUsingAWebView(pageReader), gateway to classUsingAWebView(gateway)),
        )

        assertEquals("$gateway.open uses android/webkit/WebView", failure?.message?.substringAfter("\n"))
        assertEquals(
            "No network API use outside the exceptions.\n\n" +
                "A WebView is used outside the exceptions:\n$gateway.open uses android/webkit/WebView\n\n" +
                "A WebView, allowed by audit/rules.txt:\n$pageReader.open uses android/webkit/WebView\n",
            report,
        )
        assertEquals(
            "$pageReader.open uses android/webkit/WebView",
            scanClasses(":app", mapOf(pageReader to classUsingAWebView(pageReader))).first?.message?.substringAfter("\n"),
        )
    }

    @Test
    fun thePageReadersPackageMayUseNoOtherNetworkApi() {
        assertEquals("$pageReader.open uses java/net/Socket", scan(":core:privacy", pageReader).first?.message?.substringAfter("\n"))
    }

    @Test
    fun jsoupsHttpClientFailsTheBuild() {
        val reader = "dev/kestrel/datatools/web/ReadableText"
        val connecting = classWith(reader) {
            visitMethodInsn(Opcodes.INVOKESTATIC, "org/jsoup/Jsoup", "connect", "(Ljava/lang/String;)Lorg/jsoup/Connection;", false)
        }

        val (failure, _) = scanClasses(":core:datatools", mapOf(reader to connecting))

        assertEquals("$reader.open uses org/jsoup/Jsoup.connect", failure?.message?.substringAfter("\n"))
    }
}
