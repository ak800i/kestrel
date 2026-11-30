package dev.kestrel.build.repositories;

import java.util.Map;
import org.gradle.api.GradleException;
import org.gradle.api.Plugin;
import org.gradle.api.artifacts.dsl.RepositoryHandler;
import org.gradle.api.initialization.Settings;
import org.gradle.plugin.management.PluginRequest;
import org.gradle.plugin.management.PluginResolveDetails;

/**
 * Says where every artifact of Kestrel's two builds, the main build and build-logic, comes from. Both builds apply it
 * in their settings, for their plugins and for their dependencies.
 *
 * <p>Gradle asks the repositories one after another and goes on to the next one only when a repository answers that it
 * lacks the file (HTTP 404). Any other answer, such as Maven Central's HTTP 429 (Too Many Requests) to GitHub's
 * runners, fails the build even when another repository has the file. So each group of artifacts is asked only from
 * the repository that hosts it:
 *
 * <ul>
 *   <li>Google's Maven repository: the groups {@code androidx.*} and {@code com.android.*};
 *   <li>the Gradle Plugin Portal: the group {@code org.gradle.kotlin}, build-logic's plugin {@code kotlin-dsl};
 *   <li>Maven Central: every other group.
 * </ul>
 *
 * <p>The main build's settings add sherpa-onnx's GitHub releases for that library alone.
 *
 * <p>A plugin is resolved from the module that implements it, never from its plugin marker. A marker is a POM without a
 * jar, but Gradle asks for its jar anyway, records that the jar is missing, and asks again when that record is older
 * than a day. CI restores those records from an earlier job, often more than a day old, so such a job asked Maven
 * Central for jars that do not exist. Implementation modules have their jars, which Gradle keeps without asking again.
 * So a build whose cache holds all its artifacts sends no request at all.
 */
public final class RepositoriesPlugin implements Plugin<Settings> {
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

    @Override
    public void apply(Settings settings) {
        declareRepositories(settings.getPluginManagement().getRepositories());
        declareRepositories(settings.getDependencyResolutionManagement().getRepositories());
        settings.getPluginManagement().getResolutionStrategy().eachPlugin(RepositoriesPlugin::useImplementationModule);
    }

    private static void declareRepositories(RepositoryHandler repositories) {
        repositories.exclusiveContent(google -> google
                .forRepository(repositories::google)
                .filter(content -> {
                    content.includeGroupByRegex("androidx\\..*");
                    content.includeGroupByRegex("com\\.android(\\..*)?");
                }));
        repositories.exclusiveContent(pluginPortal -> pluginPortal
                .forRepository(repositories::gradlePluginPortal)
                .filter(content -> content.includeGroup("org.gradle.kotlin")));
        repositories.mavenCentral();
    }

    private static void useImplementationModule(PluginResolveDetails details) {
        PluginRequest requested = details.getRequested();
        // Without a version the plugin is one of Gradle's own, one of build-logic's, or already on the classpath.
        if (requested.getVersion() == null) {
            return;
        }
        String id = requested.getId().getId();
        String module = PLUGIN_MODULES.get(id);
        if (module == null) {
            throw new GradleException("The plugin " + id + " has no implementation module in "
                    + RepositoriesPlugin.class.getName() + ". Add the module that its plugin marker names.");
        }
        details.useModule(module + ":" + requested.getVersion());
    }
}
