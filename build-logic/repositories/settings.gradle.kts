// The settings plugin kestrel.repositories, which both of Kestrel's builds apply. It is written in Java against Gradle's
// own API, so that building it downloads nothing. Only its tests need a download, JUnit from Maven Central, which this
// build declares for that alone.
dependencyResolutionManagement {
    repositories {
        mavenCentral {
            content {
                includeGroup("junit")
                includeGroup("org.hamcrest")
            }
        }
    }
    versionCatalogs {
        create("libs") {
            from(files("../../gradle/libs.versions.toml"))
        }
    }
}

rootProject.name = "repositories"
