package dev.kestrel.build.repositories;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import org.gradle.jvm.toolchain.JvmImplementation;
import org.gradle.jvm.toolchain.JvmVendorSpec;
import org.gradle.platform.Architecture;
import org.gradle.platform.OperatingSystem;
import org.junit.Test;

public class TemurinTest {
    private static final URI LINUX_RELEASE = URI.create("https://github.com/adoptium/temurin25-binaries/releases/download/"
            + "jdk-25.0.5.1%2B2/OpenJDK25U-jdk_x64_linux_hotspot_25.0.5.1_2.tar.gz");

    private final List<URI> asked = new ArrayList<>();

    /** Adoptium's answers: a redirect to LINUX_RELEASE for Linux on x86-64, none (HTTP 404) for every other address. */
    private final Function<URI, Optional<URI>> adoptium = address -> {
        asked.add(address);
        return address.toString().contains("/linux/x64/") ? Optional.of(LINUX_RELEASE) : Optional.empty();
    };

    @Test
    public void pinsTheReleaseThatAdoptiumsLatestBuildRedirectsTo() {
        Optional<URI> download = Temurin.latestRelease(25, Optional.of(JvmVendorSpec.ADOPTIUM), JvmImplementation.VENDOR_SPECIFIC,
                false, OperatingSystem.LINUX, Architecture.X86_64, adoptium);

        assertEquals(Optional.of(LINUX_RELEASE), download);
        assertEquals(List.of(URI.create("https://api.adoptium.net/v3/binary/latest/25/ga/linux/x64/jdk/hotspot/normal/eclipse")), asked);
    }

    @Test
    public void namesEachPlatformAsAdoptiumDoes() {
        Temurin.latestRelease(26, Optional.empty(), JvmImplementation.VENDOR_SPECIFIC, false, OperatingSystem.WINDOWS,
                Architecture.X86_64, adoptium);
        Temurin.latestRelease(26, Optional.empty(), JvmImplementation.VENDOR_SPECIFIC, false, OperatingSystem.MAC_OS,
                Architecture.AARCH64, adoptium);

        assertEquals(List.of(
                URI.create("https://api.adoptium.net/v3/binary/latest/26/ga/windows/x64/jdk/hotspot/normal/eclipse"),
                URI.create("https://api.adoptium.net/v3/binary/latest/26/ga/mac/aarch64/jdk/hotspot/normal/eclipse")), asked);
    }

    @Test
    public void offersNothingForAPlatformWithoutATemurinBuild() {
        Optional<URI> download = Temurin.latestRelease(25, Optional.of(JvmVendorSpec.ADOPTIUM), JvmImplementation.VENDOR_SPECIFIC,
                false, OperatingSystem.WINDOWS, Architecture.AARCH64, adoptium);

        assertEquals(Optional.empty(), download);
        assertEquals(1, asked.size());
    }

    @Test
    public void asksNothingForWhatTemurinIsNot() {
        assertEquals(Optional.empty(), Temurin.latestRelease(25, Optional.of(JvmVendorSpec.AZUL),
                JvmImplementation.VENDOR_SPECIFIC, false, OperatingSystem.LINUX, Architecture.X86_64, adoptium));
        assertEquals(Optional.empty(), Temurin.latestRelease(25, Optional.empty(), JvmImplementation.J9, false,
                OperatingSystem.LINUX, Architecture.X86_64, adoptium));
        assertEquals(Optional.empty(), Temurin.latestRelease(25, Optional.empty(), JvmImplementation.VENDOR_SPECIFIC, true,
                OperatingSystem.LINUX, Architecture.X86_64, adoptium));
        assertEquals(Optional.empty(), Temurin.latestRelease(25, Optional.empty(), JvmImplementation.VENDOR_SPECIFIC, false,
                OperatingSystem.FREE_BSD, Architecture.X86_64, adoptium));
        assertEquals(Optional.empty(), Temurin.latestRelease(25, Optional.empty(), JvmImplementation.VENDOR_SPECIFIC, false,
                OperatingSystem.LINUX, Architecture.X86, adoptium));
        assertTrue(asked.isEmpty());
    }
}
