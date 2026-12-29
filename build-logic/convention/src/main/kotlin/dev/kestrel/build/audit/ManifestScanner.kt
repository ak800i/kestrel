package dev.kestrel.build.audit

import org.w3c.dom.Document
import org.w3c.dom.Element
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

private const val ANDROID_NAMESPACE = "http://schemas.android.com/apk/res/android"
private const val DUMP_PERMISSION = "android.permission.DUMP"
private const val SILENT_INSTALL_PERMISSION = "android.permission.UPDATE_PACKAGES_WITHOUT_USER_ACTION"
private const val INTERNET_PERMISSION = "android.permission.INTERNET"
private const val PAGE_READER = "dev.kestrel.privacy.web.ReaderService"
private val COMPONENT_TAGS = listOf("activity", "activity-alias", "service", "receiver", "provider")

/**
 * Returns the test hooks that a merged manifest declares: the app's own components that only callers with
 * `android.permission.DUMP` may use (design spec, section 16.1). A release build must declare none. Libraries'
 * components are not test hooks, even when they require DUMP, such as AndroidX's ProfileInstallReceiver, which
 * lets adb install a startup profile.
 */
fun findTestHooks(manifest: String, applicationId: String): List<String> {
    val document = parse(manifest)
    return COMPONENT_TAGS
        .flatMap(document::elements)
        .filter { it.android("permission") == DUMP_PERMISSION }
        .map { it.android("name") }
        .filter { it.startsWith("$applicationId.") }
}

/**
 * Returns what in a merged manifest would let the hidden page reader reach the network by itself (design spec, D55 and
 * section 13.2): its service must be there, not exported and in a process of its own, and that process must be denied
 * `INTERNET`.
 */
fun findPageReaderProblems(manifest: String, applicationId: String): List<String> {
    val document = parse(manifest)
    val reader = document.elements("service").firstOrNull { it.android("name") == PAGE_READER }
        ?: return listOf("The manifest has no $PAGE_READER")
    fun processOf(element: Element): String = element.android("process").ifEmpty { applicationId }.let { if (it.startsWith(":")) applicationId + it else it }
    val process = processOf(reader)
    return buildList {
        if (reader.android("exported") == "true") add("The page reader is exported")
        when {
            process == applicationId -> add("The page reader must have a process of its own")
            document.elements("processes").none { deniesInternet(it) { process == processOf(it) } } ->
                add("The process $process of the page reader is not denied $INTERNET_PERMISSION")
        }
    }
}

/**
 * Returns the permission of a merged manifest that would let Kestrel install an app without the owner's tap (design spec,
 * D56 and section 13.6).
 */
fun findSilentInstallPermissions(manifest: String): List<String> =
    parse(manifest).elements("uses-permission").map { it.android("name") }.filter { it == SILENT_INSTALL_PERMISSION }

/**
 * Whether the `processes` element denies `INTERNET` to the process that [isWanted] picks. As in Android's parser, a
 * process starts with the denials that stand before it, and a later line wins over an earlier one.
 */
private fun deniesInternet(processes: Element, isWanted: (Element) -> Boolean): Boolean {
    var denied = false
    for (child in processes.children()) {
        if (child.tagName == "process" && isWanted(child)) return child.children().fold(denied, ::afterRule)
        denied = afterRule(denied, child)
    }
    return false
}

private fun afterRule(denied: Boolean, rule: Element): Boolean = when {
    rule.android("name") != INTERNET_PERMISSION -> denied
    rule.tagName == "deny-permission" -> true
    rule.tagName == "allow-permission" -> false
    else -> denied
}

private fun parse(manifest: String): Document {
    val factory = DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = true
        setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
    }
    return factory.newDocumentBuilder().parse(manifest.byteInputStream())
}

private fun Document.elements(tag: String): List<Element> =
    getElementsByTagName(tag).let { nodes -> (0 until nodes.length).map { nodes.item(it) as Element } }

private fun Element.children(): List<Element> = childNodes.let { nodes -> (0 until nodes.length).map(nodes::item) }.filterIsInstance<Element>()

private fun Element.android(attribute: String): String = getAttributeNS(ANDROID_NAMESPACE, attribute)
