package dev.kestrel.build.repositories;

import java.net.URI;
import java.util.Optional;
import java.util.function.Function;
import org.gradle.jvm.toolchain.JvmImplementation;
import org.gradle.jvm.toolchain.JvmVendorSpec;
import org.gradle.platform.Architecture;
import org.gradle.platform.OperatingSystem;

/**
 * Finds Eclipse Temurin's latest release of a Java version, the JDK that Kestrel builds on. Adoptium's API answers its
 * address for the latest build of a version with a redirect to that release's file on GitHub, which this class returns.
 */
final class Temurin {
    /** The {@code java.vendor} of Temurin's JDKs, which a vendor criterion has to accept. */
    private static final String VENDOR = "Eclipse Adoptium";

    private Temurin() {
    }

    /**
     * The download of Temurin's latest release of {@code version} for the platform, or none when Temurin is not what the
     * criteria ask for or has no build for the platform.
     *
     * @param redirect where Adoptium redirects an address to, or none when it has no file there (HTTP 404)
     */
    static Optional<URI> latestRelease(int version, Optional<JvmVendorSpec> vendor, JvmImplementation implementation,
            boolean nativeImageCapable, OperatingSystem operatingSystem, Architecture architecture,
            Function<URI, Optional<URI>> redirect) {
        if (!vendor.map(spec -> spec.matches(VENDOR)).orElse(true) || implementation != JvmImplementation.VENDOR_SPECIFIC
                || nativeImageCapable) {
            return Optional.empty();
        }
        Optional<String> os = adoptiumName(operatingSystem);
        Optional<String> arch = adoptiumName(architecture);
        if (os.isEmpty() || arch.isEmpty()) {
            return Optional.empty();
        }
        return redirect.apply(URI.create("https://api.adoptium.net/v3/binary/latest/" + version + "/ga/" + os.get() + "/"
                + arch.get() + "/jdk/hotspot/normal/eclipse"));
    }

    private static Optional<String> adoptiumName(OperatingSystem operatingSystem) {
        switch (operatingSystem) {
            case LINUX:
                return Optional.of("linux");
            case WINDOWS:
                return Optional.of("windows");
            case MAC_OS:
                return Optional.of("mac");
            default:
                return Optional.empty();
        }
    }

    private static Optional<String> adoptiumName(Architecture architecture) {
        switch (architecture) {
            case X86_64:
                return Optional.of("x64");
            case AARCH64:
                return Optional.of("aarch64");
            default:
                return Optional.empty();
        }
    }
}
