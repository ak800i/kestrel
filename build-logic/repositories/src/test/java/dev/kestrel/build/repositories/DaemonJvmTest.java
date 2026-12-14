package dev.kestrel.build.repositories;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.Test;

/**
 * The one JDK of every environment, as gradle/gradle-daemon-jvm.properties pins it: Gradle runs its daemon, and so the
 * whole build, on that JDK, and downloads it from the release that the file names wherever it has none.
 */
public class DaemonJvmTest {
    private static final Pattern RELEASE = Pattern.compile(
            "https://github\\.com/adoptium/temurin(\\d+)-binaries/releases/download/(jdk-[^/]+)/[^/]+\\.(tar\\.gz|zip)");

    @Test
    public void pinsOneTemurinReleaseForEveryPlatformThatKestrelIsBuiltOn() throws IOException {
        Properties criteria = criteria();
        int version = Integer.parseInt(criteria.getProperty("toolchainVersion"));
        assertEquals("ADOPTIUM", criteria.getProperty("toolchainVendor"));

        Map<String, String> downloads = new TreeMap<>();
        for (String name : criteria.stringPropertyNames()) {
            if (name.startsWith("toolchainUrl.")) {
                downloads.put(name, criteria.getProperty(name));
            }
        }
        // CI and the cloud agent build on Linux, the owner's PC on Windows, all on x86-64.
        assertNotNull(downloads.get("toolchainUrl.LINUX.X86_64"));
        assertNotNull(downloads.get("toolchainUrl.WINDOWS.X86_64"));

        Set<String> releases = new TreeSet<>();
        for (Map.Entry<String, String> download : downloads.entrySet()) {
            Matcher release = RELEASE.matcher(download.getValue());
            assertTrue(download.getKey() + " names no Temurin release: " + download.getValue(), release.matches());
            assertEquals(download.getKey(), String.valueOf(version), release.group(1));
            releases.add(release.group(2));
        }
        assertEquals("every platform downloads the same release", 1, releases.size());
    }

    /** The criteria file of the main build; the tests run in build-logic/repositories. */
    private static Properties criteria() throws IOException {
        Properties criteria = new Properties();
        try (Reader reader = Files.newBufferedReader(Path.of("../../gradle/gradle-daemon-jvm.properties"))) {
            criteria.load(reader);
        }
        return criteria;
    }
}
