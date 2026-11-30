pluginManagement {
    includeBuild("repositories")
}

// Google's Maven repository, the Gradle Plugin Portal and Maven Central, each only for the groups that it hosts.
plugins {
    id("kestrel.repositories")
}

dependencyResolutionManagement {
    versionCatalogs {
        create("libs") {
            from(files("../gradle/libs.versions.toml"))
        }
    }
}

rootProject.name = "build-logic"
include(":convention")
