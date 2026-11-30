plugins {
    `java-gradle-plugin`
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

gradlePlugin {
    plugins {
        create("repositories") {
            id = "kestrel.repositories"
            implementationClass = "dev.kestrel.build.repositories.RepositoriesPlugin"
        }
    }
}
