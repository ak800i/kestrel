package dev.kestrel.build.audit

import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.Handle
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type

data class NetworkFinding(val className: String, val methodName: String, val reference: String) {
    override fun toString(): String = "$className.$methodName uses $reference"
}

/** Which JVM and Android APIs count as network access (design spec, section 13.2). */
object NetworkApiRules {
    private val networkTypes = setOf(
        "java/net/Socket", "java/net/ServerSocket", "java/net/DatagramSocket", "java/net/MulticastSocket",
        "java/net/URLConnection", "java/net/HttpURLConnection", "java/net/JarURLConnection",
        "java/nio/channels/SocketChannel", "java/nio/channels/ServerSocketChannel",
        "java/nio/channels/DatagramChannel", "java/nio/channels/AsynchronousSocketChannel",
        "java/nio/channels/AsynchronousServerSocketChannel",
        "android/webkit/WebView", "android/app/DownloadManager", "android/location/Geocoder",
        // Only the gateway may build an OkHttp client. Other code uses the gateway's Call.Factory.
        "okhttp3/OkHttpClient", "okhttp3/OkHttpClient\$Builder",
        // OkHttp's and Android's name lookups send a host name to the network's resolver outside the gateway's allowlist and log.
        "okhttp3/Dns", "android/net/DnsResolver",
    )
    private val networkPackages = listOf(
        "java/net/http/", "javax/net/", "android/net/http/", "org/chromium/net/",
        "okhttp3/Dns\$", "okhttp3/android/", "okhttp3/dnsoverhttps/", "android/net/DnsResolver\$",
    )
    private val inetAddressLookups = setOf(
        "getByName", "getAllByName", "getLocalHost", "isReachable", "getHostName", "getCanonicalHostName",
    )

    // A call through a receiver or class typed Inet4Address or Inet6Address names that class as its owner.
    private val networkMethods = mapOf(
        // equals, hashCode and sameFile resolve the URL's host to compare addresses (URL's Javadoc).
        "java/net/URL" to setOf("openConnection", "openStream", "getContent", "equals", "hashCode", "sameFile"),
        "java/net/InetAddress" to inetAddressLookups,
        "java/net/Inet4Address" to inetAddressLookups,
        "java/net/Inet6Address" to inetAddressLookups,
        // A reverse lookup when the address was built from an InetAddress without a name.
        "java/net/InetSocketAddress" to setOf("getHostName"),
        "android/net/Network" to setOf("openConnection", "bindSocket", "getSocketFactory", "getByName", "getAllByName"),
    )

    /** Calls that are network access only with this descriptor: this constructor looks the name up at once. */
    private val networkSignatures = mapOf(
        "java/net/InetSocketAddress" to setOf("<init>(Ljava/lang/String;I)V"),
    )
    private val typeInDescriptor = Regex("L([^;]+);")

    fun isNetworkType(internalName: String): Boolean =
        internalName in networkTypes || networkPackages.any { internalName.startsWith(it) }

    fun isNetworkCall(owner: String, name: String, descriptor: String): Boolean =
        isNetworkType(owner) ||
            networkMethods[owner]?.contains(name) == true ||
            networkSignatures[owner]?.contains(name + descriptor) == true ||
            (owner.startsWith("kotlin/io/") && descriptor.contains("Ljava/net/URL;")) ||
            typeInDescriptor.findAll(descriptor).any { isNetworkType(it.groupValues[1]) }
}

/**
 * The model download's tag lets a request reach the model hosts (release plan), so only the classes that an
 * `allow-model-download-tag` rule names may use it.
 */
object ModelDownloadTagRules {
    const val TAG = "dev/kestrel/privacy/network/ModelDownloadTag"

    /** Finds every reference to the tag. Its constant LOG_PATH is copied into the classes that use it, so it counts as none. */
    fun scanner() = NetworkApiScanner(isType = { it == TAG }) { owner, _, descriptor -> owner == TAG || descriptor.contains("L$TAG;") }
}

/**
 * Finds references to network APIs in compiled JVM classes: to the types that [isType] names, and to the calls that
 * [isCall] names by their owner, name and descriptor.
 */
class NetworkApiScanner(
    private val isType: (String) -> Boolean = NetworkApiRules::isNetworkType,
    private val isCall: (String, String, String) -> Boolean = NetworkApiRules::isNetworkCall,
) {
    fun scan(classBytes: ByteArray): List<NetworkFinding> {
        val findings = mutableListOf<NetworkFinding>()
        val reader = ClassReader(classBytes)
        val className = reader.className
        reader.accept(
            object : ClassVisitor(Opcodes.ASM9) {
                override fun visitMethod(
                    access: Int,
                    name: String,
                    descriptor: String,
                    signature: String?,
                    exceptions: Array<out String>?,
                ): MethodVisitor {
                    val methodName = name
                    return object : MethodVisitor(Opcodes.ASM9) {
                        override fun visitMethodInsn(opcode: Int, owner: String, name: String, descriptor: String, isInterface: Boolean) {
                            if (isCall(owner, name, descriptor)) {
                                findings += NetworkFinding(className, methodName, "$owner.$name")
                            }
                        }

                        override fun visitTypeInsn(opcode: Int, type: String) {
                            if (isType(type)) findings += NetworkFinding(className, methodName, type)
                        }

                        override fun visitFieldInsn(opcode: Int, owner: String, name: String, descriptor: String) {
                            if (isType(owner)) findings += NetworkFinding(className, methodName, "$owner.$name")
                        }

                        override fun visitLdcInsn(value: Any?) {
                            if (value is Type && value.sort == Type.OBJECT && isType(value.internalName)) {
                                findings += NetworkFinding(className, methodName, value.internalName)
                            }
                        }

                        override fun visitInvokeDynamicInsn(
                            name: String,
                            descriptor: String,
                            bootstrapMethodHandle: Handle,
                            vararg bootstrapMethodArguments: Any?,
                        ) {
                            bootstrapMethodArguments.filterIsInstance<Handle>().forEach { handle ->
                                if (isCall(handle.owner, handle.name, handle.desc)) {
                                    findings += NetworkFinding(className, methodName, "${handle.owner}.${handle.name}")
                                }
                            }
                        }
                    }
                }
            },
            ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES,
        )
        return findings.distinct()
    }
}
