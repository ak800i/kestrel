package dev.kestrel.eval.androidworld

import dev.kestrel.eval.device.Device
import dev.kestrel.eval.device.DeviceKind
import dev.kestrel.eval.device.FakeAdb
import dev.kestrel.eval.device.FakeClock
import dev.kestrel.eval.device.TestAvdFixtures
import dev.kestrel.eval.device.TestDevice
import dev.kestrel.eval.egress.PcapBuilder
import dev.kestrel.eval.egress.PcapdroidKeys
import dev.kestrel.eval.hook.HookClient
import dev.kestrel.eval.hook.Hooks
import java.nio.file.Files
import java.nio.file.Path

/**
 * kestrel-aw with Kestrel as a trial's open, task and close find it (plan 9B, Task 3): the device check's facts
 * ([FakeBenchmarkDevice]), the build that [manifest] names, a Copilot profile with its credential, the global test mode on,
 * listening off, PCAPdroid set up, and the hooks of a benchmark session, which keeps the overrides that it was opened with.
 */
class BenchmarkWorld {
    val adb: FakeAdb = FakeBenchmarkDevice.adb()
    val clock = FakeClock()
    val device = Device(adb, TestDevice(adb.serial, DeviceKind.EMULATOR, 33, TestAvdFixtures.BENCHMARK), clock)
    val hooks = Hooks(HookClient(device))
    val root: Path = Files.createTempDirectory("aw-root")
    val trial: Path = root.resolve("trial")
    val keys = PcapdroidKeys(root.resolve("pcapdroid-keys.json")).apply { put(adb.serial, "key-1") }
    var testMode = "on"
    var listening = "off"
    var live = "off"
    var screen = "on"
    var capturing = false
    var adbdRoot = false
    var sessions = mutableListOf<String>()
    var stored = MANIFEST_OVERRIDES
    val order = mutableListOf<String>()
    val accessibility = FakeAccessibility(order)
    val collectors = FakeCollectors()

    /** git's answer to which paths that can change a run of Kestrel differ between two commits; null when git failed. */
    var kestrelChanges: (String, String) -> List<String>? = { _, _ -> listOf("core/agent/src/main/kotlin/dev/kestrel/agent/Agent.kt") }

    init {
        adb.props["persist.sys.timezone"] = "Europe/Belgrade"
        adb.on("""^whoami$""") { if (adbdRoot) "root" else "shell" }
        adb.hostOut = { args -> if (args == listOf("root")) "restarting adbd as root".also { adbdRoot = true } else "" }
        adb.hook("STATE") { "screen=$screen testMode=$testMode commit=$COMMIT dirty=0 contextAnswer=yes" }
        adb.hook("PROVIDER_STANDIN") { "standin=off profile=copilot copilot=1 id=profile-1 credential=present" }
        adb.hook("VOICE_STATE") { "mode=$listening" }
        adb.hook("VOICE") { if (it["event"] == "off") listening = "idle"; "sent=${it["event"]}" }
        adb.hook("AGENT_LIVE") { extras -> extras["on"]?.let { order.add("live:$it"); live = if (it == "true") "on" else "off" }; "live=$live" }
        adb.hook("NETWORK_ALLOWLIST") { "hosts=api.githubcopilot.com modelHosts=*.hf.co" }
        adb.hook("BENCHMARK_ATTEST") { "attested session=${it["session"]} bound=${it["bound"]}" }
        adb.hook("BENCHMARK_CLOCK") { extras ->
            order.add("clock:" + (extras["utc"] ?: if (extras["clear"] == "true") "clear" else "read"))
            if (extras["utc"] != null) "clock=set skewMs=0" else "clock=device"
        }
        adb.hook("CUSTOMIZATION_EVAL") { extras ->
            when (extras["do"]) {
                "open" -> {
                    sessions.add("b${sessions.size + 1}")
                    "session=${sessions.last()} fixture=none approved=0 overrides=$stored"
                }
                "reopen" -> "session=${extras["session"]} reopened=yes overrides=$stored"
                "list" -> "sessions=${sessions.size} ids=${sessions.joinToString(",").ifEmpty { "none" }}"
                "close" -> {
                    order.add("session-closed")
                    sessions.remove(extras["session"])
                    "closed=yes"
                }
                else -> "unknown"
            }
        }
        adb.on("""^dumpsys package dev\.kestrel$""") { "Packages:\n  Package [dev.kestrel] (1):\n    userId=10234\n    versionCode=7 minSdk=33\n    versionName=1.2.0\n    lastUpdateTime=2026-12-15 20:00:00\n" + adb.runtimePermissions("dev.kestrel") }
        adb.on("""^pm path dev\.kestrel$""") { "package:/data/app/dev.kestrel-1/base.apk" }
        adb.on("""^sha256sum '/data/app/dev\.kestrel-1/base\.apk'$""") { "$APK  /data/app/dev.kestrel-1/base.apk" }
        adb.on("""^pm list packages com\.emanuelef\.remote_capture$""") { "package:com.emanuelef.remote_capture" }
        adb.on("""^pm list packages com\.google\.androidenv\.accessibilityforwarder$""") { "" }
        adb.on("""^dumpsys activity services com\.emanuelef\.remote_capture$""") { if (capturing) "  * ServiceRecord{1 u0 com.emanuelef.remote_capture/.CaptureService}" else "" }
        adb.on("""^am start -n com\.emanuelef\.remote_capture/\S+ -e action (start|stop)""") { match ->
            capturing = match.groupValues[1] == "start"
            order.add("capture:${match.groupValues[1]}")
            if (capturing) collectors.connect() else collectors.streamEnds()
            ""
        }
    }

    fun manifest(kind: String = "trial", overrides: String = """{"mode":"full-auto","screenshots":"all","testMode":"off","dataTools":"off"}""", configuration: String = "b") {
        Files.createDirectories(trial)
        Files.writeString(
            trial.resolve(BenchmarkManifest.FILE),
            """{"kind":"$kind","kestrel":{"commit":"$COMMIT","apkSha256":"$APK","configuration":"$configuration","model":null,"overrides":$overrides,""" +
                """"limits":{"minutes":60,"credits":"none"}},"androidWorld":{"seed":30}}""",
        )
    }

    fun opening() = BenchmarkOpen(
        trial, device, hooks, clock, BenchmarkAvdGuard(BenchmarkDeviceCheck(adb, FakeBenchmarkDevice.AVD), hooks), accessibility, BenchmarkCapture(device, clock, keys, collectors),
        { BenchmarkDeviceCheck(adb, FakeBenchmarkDevice.AVD).check() }, { "20261215-210000" }, { from, to -> kestrelChanges(from, to) },
    )

    /**
     * The PC's collectors of the trial's captures: each listens on [port], takes PCAPdroid's stream when PCAPdroid starts,
     * and when PCAPdroid stops, writes [stream] into its capture's file (none when it is null, as for a file that went
     * missing) and ends.
     */
    class FakeCollectors : CaptureCollectors {
        var port = 5577
        var stream: ByteArray? = PcapBuilder().bytes()
        val running = mutableMapOf<Long, Pair<Path, Path>>()
        private var nextPid = 4000L

        override fun start(pcap: Path, state: Path, log: Path): Long {
            val pid = nextPid++
            running[pid] = pcap to state
            CollectorState.write(state, CollectorState(port, pid, CollectorState.LISTENING))
            return pid
        }

        fun connect() = running.forEach { (pid, files) -> CollectorState.write(files.second, CollectorState(port, pid, CollectorState.STREAMING)) }

        /** PCAPdroid's stream ends, as at its stop: each running collector writes its file and ends. */
        fun streamEnds() {
            for ((pid, files) in running) {
                stream?.let { Files.write(files.first, it) }
                CollectorState.write(files.second, CollectorState(port, pid, CollectorState.ENDED, (stream?.size ?: 0).toLong()))
            }
            running.clear()
        }

        override fun alive(pid: Long): Boolean = pid in running

        override fun end(pid: Long) {
            running.remove(pid)
        }
    }

    /** The accessibility settings as a script saves and restores them, which records each restore. */
    class FakeAccessibility(private val order: MutableList<String>) : dev.kestrel.eval.run.AccessibilitySettings {
        var saved = mapOf("enabled_accessibility_services" to "null")
        var restoresOk = true

        override fun save(): Map<String, String> = saved

        override fun restore(saved: Map<String, String>): Boolean {
            order.add("accessibility")
            return restoresOk
        }
    }

    companion object {
        const val COMMIT = "0123456789abcdef0123456789abcdef01234567"
        val APK = "a".repeat(64)
        const val MANIFEST_OVERRIDES = "mode:full-auto,screenshots:all,testMode:off,dataTools:off,benchmark:yes"
    }
}
