plugins {
    `java-gradle-plugin`
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    testImplementation(libs.junit)
}

tasks.test {
    // RoutingTest reads the version catalog's plugins.
    inputs.file("../../gradle/libs.versions.toml").withPathSensitivity(PathSensitivity.NONE).withPropertyName("versionCatalog")
    // DaemonJvmTest reads the main build's JDK criteria.
    inputs.file("../../gradle/gradle-daemon-jvm.properties").withPathSensitivity(PathSensitivity.NONE)
        .withPropertyName("daemonJvmCriteria")
}

gradlePlugin {
    plugins {
        create("repositories") {
            id = "kestrel.repositories"
            implementationClass = "dev.kestrel.build.repositories.RepositoriesPlugin"
        }
    }
}
