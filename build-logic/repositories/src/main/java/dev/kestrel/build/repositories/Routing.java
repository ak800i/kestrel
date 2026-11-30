package dev.kestrel.build.repositories;

import java.util.List;
import java.util.Map;
import org.gradle.api.GradleException;

/**
 * Which repository hosts which groups of artifacts, and which module implements each external plugin of Kestrel's
 * builds. {@link RepositoriesPlugin} declares the repositories from these tables.
 *
 * <p>A group that no pattern names is asked only from Maven Central. Google's Maven repository also hosts groups under
 * {@code com.google.*}, such as {@code com.google.android.material} and {@code com.google.android.gms}, but most of
 * {@code com.google.*} (Guava, Protobuf, Gson, KSP) is on Maven Central, so those groups are not routed to Google. A
 * new dependency from a group that only Google hosts fails with Gradle's "Could not find …", which lists only Maven
 * Central's address: add its group to {@link #GOOGLE_GROUPS}.
 */
public final class Routing {
    /** The repositories, in the order in which the settings declare them. */
    public enum Repository { GOOGLE, GRADLE_PLUGIN_PORTAL, MAVEN_CENTRAL }

    /** The groups that only Google's Maven repository is asked for, as regular expressions of the whole group. */
    public static final List<String> GOOGLE_GROUPS = List.of("androidx\\..*", "com\\.android(\\..*)?");

    /**
     * The groups that only the Gradle Plugin Portal is asked for: the implementation of build-logic's plugin
     * {@code kotlin-dsl}. Only plugins come from the Portal, so it is declared for plugins and not for dependencies.
     */
    public static final List<String> PLUGIN_PORTAL_GROUPS = List.of("org\\.gradle\\.kotlin");

    /** Each external plugin of the builds and the module that implements it, as the plugin's marker names it. */
    private static final Map<String, String> PLUGIN_MODULES = Map.of(
            "com.android.application", "com.android.tools.build:gradle",
            "com.android.library", "com.android.tools.build:gradle",
            "androidx.room", "androidx.room:room-gradle-plugin",
            "com.google.devtools.ksp", "com.google.devtools.ksp:symbol-processing-gradle-plugin",
            "org.jetbrains.kotlin.jvm", "org.jetbrains.kotlin:kotlin-gradle-plugin",
            "org.jetbrains.kotlin.plugin.compose", "org.jetbrains.kotlin:compose-compiler-gradle-plugin",
            "org.jetbrains.kotlin.plugin.serialization", "org.jetbrains.kotlin:kotlin-serialization",
            "org.gradle.kotlin.kotlin-dsl", "org.gradle.kotlin:gradle-kotlin-dsl-plugins");

    private Routing() {
    }

    /** The one repository that Gradle asks for the group's artifacts. */
    public static Repository repositoryOf(String group) {
        if (GOOGLE_GROUPS.stream().anyMatch(group::matches)) {
            return Repository.GOOGLE;
        }
        if (PLUGIN_PORTAL_GROUPS.stream().anyMatch(group::matches)) {
            return Repository.GRADLE_PLUGIN_PORTAL;
        }
        return Repository.MAVEN_CENTRAL;
    }

    /** The coordinates of the module that implements the plugin in this version; fails for a plugin without one. */
    public static String implementationModule(String pluginId, String version) {
        String module = PLUGIN_MODULES.get(pluginId);
        if (module == null) {
            throw new GradleException("The plugin " + pluginId + " has no implementation module in "
                    + Routing.class.getName() + ". Add the module that its plugin marker names.");
        }
        return module + ":" + version;
    }
}
