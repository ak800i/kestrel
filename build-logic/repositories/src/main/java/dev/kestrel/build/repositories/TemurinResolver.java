package dev.kestrel.build.repositories;

import java.io.IOException;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Optional;
import org.gradle.api.GradleException;
import org.gradle.jvm.toolchain.JavaToolchainDownload;
import org.gradle.jvm.toolchain.JavaToolchainRequest;
import org.gradle.jvm.toolchain.JavaToolchainResolver;
import org.gradle.jvm.toolchain.JavaToolchainSpec;

/**
 * Gradle's toolchain repository for Temurin, asked by {@code updateDaemonJvm} for the release that
 * gradle/gradle-daemon-jvm.properties pins on each platform (docs/building.md, "The JDK").
 */
public abstract class TemurinResolver implements JavaToolchainResolver {
    private static final Duration TIMEOUT = Duration.ofSeconds(60);

    @Override
    public Optional<JavaToolchainDownload> resolve(JavaToolchainRequest request) {
        JavaToolchainSpec spec = request.getJavaToolchainSpec();
        return Temurin.latestRelease(spec.getLanguageVersion().get().asInt(),
                Optional.ofNullable(spec.getVendor().getOrNull()), spec.getImplementation().get(),
                spec.getNativeImageCapable().getOrElse(false), request.getBuildPlatform().getOperatingSystem(),
                request.getBuildPlatform().getArchitecture(), TemurinResolver::redirect).map(JavaToolchainDownload::fromUri);
    }

    /** Where Adoptium redirects {@code address} to, or none when it answers that it has no such file. */
    private static Optional<URI> redirect(URI address) {
        HttpClient client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER)
                .proxy(ProxySelector.getDefault()).connectTimeout(TIMEOUT).build();
        HttpRequest head = HttpRequest.newBuilder(address).method("HEAD", HttpRequest.BodyPublishers.noBody())
                .timeout(TIMEOUT).build();
        HttpResponse<Void> response;
        try {
            response = client.send(head, HttpResponse.BodyHandlers.discarding());
        } catch (IOException e) {
            throw new GradleException("Adoptium did not answer " + address, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new GradleException("Interrupted while asking Adoptium " + address, e);
        }
        int status = response.statusCode();
        if (status == 404) {
            return Optional.empty();
        }
        Optional<String> location = response.headers().firstValue("Location");
        if (status / 100 != 3 || location.isEmpty()) {
            throw new GradleException("Adoptium answered " + address + " with HTTP " + status + " and no redirect");
        }
        return Optional.of(address.resolve(location.get()));
    }
}
