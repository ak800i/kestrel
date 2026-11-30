package dev.kestrel.build.repositories;

import static dev.kestrel.build.repositories.Routing.Repository.GOOGLE;
import static dev.kestrel.build.repositories.Routing.Repository.GRADLE_PLUGIN_PORTAL;
import static dev.kestrel.build.repositories.Routing.Repository.MAVEN_CENTRAL;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.gradle.api.GradleException;
import org.junit.Test;

public class RoutingTest {
    @Test
    public void googleIsAskedOnlyForAndroidxAndComAndroid() {
        for (String group : List.of("androidx.core", "androidx.compose.ui", "androidx.room", "com.android",
                "com.android.application", "com.android.tools.build", "com.android.tools.lint")) {
            assertEquals(group, GOOGLE, Routing.repositoryOf(group));
        }
    }

    @Test
    public void mavenCentralIsAskedForEveryOtherGroupThatTheBuildUses() {
        for (String group : List.of("org.jetbrains.kotlin", "org.jetbrains.kotlinx", "com.google.guava",
                "com.google.protobuf", "com.google.devtools.ksp", "com.squareup.okhttp3", "junit", "org.ow2.asm",
                "com.microsoft.onnxruntime", "androidx", "com.androidx", "com.android-tools")) {
            assertEquals(group, MAVEN_CENTRAL, Routing.repositoryOf(group));
        }
    }

    @Test
    public void thePluginPortalIsAskedOnlyForKotlinDslsImplementation() {
        assertEquals(GRADLE_PLUGIN_PORTAL, Routing.repositoryOf("org.gradle.kotlin"));
        assertEquals(MAVEN_CENTRAL, Routing.repositoryOf("org.gradle.kotlin.kotlin-dsl"));
    }

    @Test
    public void aPluginResolvesFromTheModuleThatItsMarkerNames() {
        assertEquals("com.android.tools.build:gradle:9.5.1", Routing.implementationModule("com.android.application", "9.5.1"));
        assertEquals("org.gradle.kotlin:gradle-kotlin-dsl-plugins:6.7.13",
                Routing.implementationModule("org.gradle.kotlin.kotlin-dsl", "6.7.13"));
    }

    @Test
    public void everyPluginOfTheVersionCatalogHasAnImplementationModule() throws IOException {
        List<String> ids = catalogPluginIds();
        assertTrue("the catalog's [plugins] were not found", ids.size() >= 7);
        for (String id : ids) {
            assertTrue(id, Routing.implementationModule(id, "1").endsWith(":1"));
        }
    }

    @Test
    public void aPluginWithoutAnImplementationModuleFailsWithWhatToDo() {
        GradleException failure = assertThrows(GradleException.class,
                () -> Routing.implementationModule("com.example.unmapped", "1.0"));
        assertEquals("The plugin com.example.unmapped has no implementation module in "
                + "dev.kestrel.build.repositories.Routing. Add the module that its plugin marker names.", failure.getMessage());
    }

    /** The plugin ids of gradle/libs.versions.toml's section [plugins]; the tests run in build-logic/repositories. */
    private static List<String> catalogPluginIds() throws IOException {
        String catalog = Files.readString(Path.of("../../gradle/libs.versions.toml"));
        String plugins = catalog.substring(catalog.indexOf("[plugins]"));
        int next = plugins.indexOf("\n[", 1);
        Matcher id = Pattern.compile("id = \"([^\"]+)\"").matcher(next < 0 ? plugins : plugins.substring(0, next));
        List<String> ids = new ArrayList<>();
        while (id.find()) {
            ids.add(id.group(1));
        }
        return ids;
    }
}
