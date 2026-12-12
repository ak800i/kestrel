package dev.kestrel.build.repositories;

import java.util.List;
import java.util.function.Supplier;
import javax.inject.Inject;
import org.gradle.api.Plugin;
import org.gradle.api.artifacts.dsl.RepositoryHandler;
import org.gradle.api.artifacts.repositories.ArtifactRepository;
import org.gradle.api.initialization.Settings;
import org.gradle.api.plugins.ExtensionAware;
import org.gradle.jvm.toolchain.JavaToolchainResolverRegistry;
import org.gradle.jvm.toolchain.JvmToolchainManagement;
import org.gradle.plugin.management.PluginRequest;
import org.gradle.plugin.management.PluginResolveDetails;

/**
 * Says where every artifact of Kestrel's two builds, the main build and build-logic, comes from. Both builds apply it
 * in their settings, for their plugins and for their dependencies, from the tables of {@link Routing}.
 *
 * <p>Gradle asks the repositories one after another and goes on to the next one only when a repository answers that it
 * lacks the file (HTTP 404). Any other answer, such as Maven Central's HTTP 429 (Too Many Requests) to GitHub's
 * runners, fails the build even when another repository has the file. So each group of artifacts is asked only from
 * the repository that hosts it:
 *
 * <ul>
 *   <li>Google's Maven repository: the groups {@code androidx.*} and {@code com.android.*};
 *   <li>the Gradle Plugin Portal, for plugins only: the group {@code org.gradle.kotlin}, build-logic's plugin
 *       {@code kotlin-dsl};
 *   <li>Maven Central: every other group. A group that only Google hosts, such as {@code com.google.android.material},
 *       is not found until it is added to {@link Routing#GOOGLE_GROUPS}.
 * </ul>
 *
 * <p>The main build's settings add sherpa-onnx's GitHub releases for that library alone.
 *
 * <p>A plugin is resolved from the module that implements it, never from its plugin marker. A marker is a POM without a
 * jar, but Gradle asks for its jar anyway, records that the jar is missing, and asks again when that record is older
 * than a day. CI restores those records from an earlier job, often more than a day old, so such a job asked Maven
 * Central for jars that do not exist. Implementation modules have their jars, which Gradle keeps without asking again.
 * So a build whose cache holds all its artifacts sends no request at all.
 *
 * <p>The JDK that both builds run on comes from Eclipse Temurin's releases on GitHub. {@link TemurinResolver} is the
 * one toolchain repository, which {@code updateDaemonJvm} asks for the addresses that gradle/gradle-daemon-jvm.properties
 * pins (docs/building.md, "The JDK").
 */
public abstract class RepositoriesPlugin implements Plugin<Settings> {
    @Inject
    protected abstract JavaToolchainResolverRegistry getToolchainResolverRegistry();

    @Override
    public void apply(Settings settings) {
        RepositoryHandler plugins = settings.getPluginManagement().getRepositories();
        declare(plugins, Routing.GOOGLE_GROUPS, plugins::google);
        declare(plugins, Routing.PLUGIN_PORTAL_GROUPS, plugins::gradlePluginPortal);
        plugins.mavenCentral();

        RepositoryHandler dependencies = settings.getDependencyResolutionManagement().getRepositories();
        declare(dependencies, Routing.GOOGLE_GROUPS, dependencies::google);
        dependencies.mavenCentral();

        settings.getPluginManagement().getResolutionStrategy().eachPlugin(RepositoriesPlugin::useImplementationModule);

        settings.getPlugins().apply("jvm-toolchain-management");
        getToolchainResolverRegistry().register(TemurinResolver.class);
        ((ExtensionAware) settings.getToolchainManagement()).getExtensions().getByType(JvmToolchainManagement.class)
                .getJavaRepositories()
                .repository("Temurin", repository -> repository.getResolverClass().set(TemurinResolver.class));
    }

    /** Declares the repository that {@code repository} adds as the only one that is asked for the groups. */
    private static void declare(RepositoryHandler repositories, List<String> groups,
            Supplier<? extends ArtifactRepository> repository) {
        repositories.exclusiveContent(exclusive -> exclusive
                .forRepository(repository::get)
                .filter(content -> groups.forEach(content::includeGroupByRegex)));
    }

    private static void useImplementationModule(PluginResolveDetails details) {
        PluginRequest requested = details.getRequested();
        // Without a version the plugin is one of Gradle's own, one of build-logic's, or already on the classpath.
        if (requested.getVersion() != null) {
            details.useModule(Routing.implementationModule(requested.getId().getId(), requested.getVersion()));
        }
    }
}
