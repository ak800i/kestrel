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
}

gradlePlugin {
    plugins {
        create("repositories") {
            id = "kestrel.repositories"
            implementationClass = "dev.kestrel.build.repositories.RepositoriesPlugin"
        }
    }
}
