package dev.kestrel.eval.device

import dev.kestrel.testavds.AvdRole
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import java.nio.file.Files
import java.nio.file.Path

/**
 * A test AVD that the scripts and the tool share, by its exact name, with its [role] (:testavds' [AvdRole]): a command that
 * needs the owner's data runs only on the owner's AVD, one that needs none of it on every test AVD but the benchmark AVD,
 * and an AndroidWorld command only on the benchmark AVD, whose emulator the scripts start with its [grpcPort] (null for
 * every other AVD).
 */
data class TestAvd(val name: String, val role: AvdRole, val grpcPort: Int? = null)

/**
 * The one registry of the test AVDs, `scripts\lib\test-avds.json`, which the scripts read too (Get-TestAvds). The tool
 * takes the AVDs that are not disposable, by name, role and gRPC port; their ports, images, hardware and locks are the
 * scripts'. A disposable AVD,
 * kestrel-release-test, exists only while scripts\upgrade-test.ps1 runs, so the tool never accepts it.
 */
object TestAvds {
    /** The registry's path in the repository. */
    val FILE: Path = Path.of("scripts", "lib", "test-avds.json")

    /** The shared test AVDs of the repository at [root]; a [Refusal] when the registry is missing or not as the scripts read it. */
    fun read(root: Path): List<TestAvd> {
        val file = root.resolve(FILE)
        if (!Files.isRegularFile(file)) throw Refusal("$FILE is missing in $root, so no test AVD is known.")
        return parse(Files.readString(file))
    }

    /**
     * The shared test AVDs of the registry's [text]; a [Refusal] for an entry without a name, a role or its disposable flag, a name
     * twice, or not exactly one owner's AVD among them. scripts\lib\TestAvds.ps1 checks the rest of the file.
     */
    fun parse(text: String): List<TestAvd> {
        val entries = ((Json.parseToJsonElement(text) as? JsonObject)?.get("avds") as? JsonArray) ?: throw Refusal("$FILE has no list 'avds'.")
        val shared = entries.mapNotNull { element ->
            val entry = element as? JsonObject ?: throw Refusal("$FILE has an entry that is no object.")
            val name = (entry["name"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: throw Refusal("$FILE has an entry without a name.")
            val role = AvdRole.named((entry["role"] as? JsonPrimitive)?.content)
                ?: throw Refusal("The test AVD $name in $FILE has no known role.")
            val disposable = (entry["disposable"]?.takeUnless { it is JsonNull } as? JsonPrimitive)?.booleanOrNull
                ?: throw Refusal("The test AVD $name in $FILE does not say whether it is disposable.")
            val grpcPort = (entry["grpcPort"]?.takeUnless { it is JsonNull } as? JsonPrimitive)?.let {
                it.intOrNull ?: throw Refusal("The test AVD $name in $FILE has a gRPC port that is no number.")
            }
            TestAvd(name, role, grpcPort).takeUnless { disposable }
        }
        if (shared.map { it.name }.toSet().size != shared.size) throw Refusal("$FILE names a test AVD twice.")
        val owners = shared.count { it.role == AvdRole.OWNER }
        if (owners != 1) throw Refusal("$FILE has $owners owner's AVDs, not 1.")
        return shared
    }
}
