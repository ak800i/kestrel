import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    `kotlin-dsl`
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    compileOnly(libs.android.gradleApi)
    compileOnly(libs.kotlin.gradlePlugin)
    implementation(libs.asm)
    testImplementation(libs.junit)
}

// KtlintTaskTest runs ktlint itself, in the version that the catalog pins, as the ktlint tasks run it: in a JVM of its own.
val ktlintForTestsDependencies = configurations.dependencyScope("ktlintForTestsDependencies")
dependencies.add(ktlintForTestsDependencies.name, libs.ktlint.cli)
val ktlintForTests = configurations.resolvable("ktlintForTests") {
    extendsFrom(ktlintForTestsDependencies.get())
    attributes {
        attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
        attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category.LIBRARY))
        attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements.JAR))
        attribute(Bundling.BUNDLING_ATTRIBUTE, objects.named(Bundling.EXTERNAL))
        attribute(TargetJvmEnvironment.TARGET_JVM_ENVIRONMENT_ATTRIBUTE, objects.named(TargetJvmEnvironment.STANDARD_JVM))
    }
}

tasks.test {
    // AuditRulesTest also reads the project's own rules and the models' manifest.
    inputs.file("../../audit/rules.txt").withPathSensitivity(PathSensitivity.NONE).withPropertyName("auditRules")
    inputs.file("../../models/manifest.json").withPathSensitivity(PathSensitivity.NONE).withPropertyName("modelManifest")
    // BuildCommitTaskTest asks git about the repository's own .gitattributes, which marks the paths that change no run of Kestrel.
    inputs.file("../../.gitattributes").withPathSensitivity(PathSensitivity.NONE).withPropertyName("gitattributes")
    // KtlintTaskTest checks files against the repository's own Kotlin style.
    inputs.file("../../.editorconfig").withPathSensitivity(PathSensitivity.NONE).withPropertyName("editorconfig")
    inputs.files(ktlintForTests).withNormalizer(ClasspathNormalizer::class.java).withPropertyName("ktlintClasspath")
    val ktlintClasspath: FileCollection = ktlintForTests.get()
    jvmArgumentProviders.add { listOf("-Dkestrel.ktlintClasspath=${ktlintClasspath.asPath}") }
}

gradlePlugin {
    plugins {
        register("androidApplication") {
            id = "kestrel.android.application"
            implementationClass = "dev.kestrel.build.AndroidApplicationConventionPlugin"
        }
        register("androidLibrary") {
            id = "kestrel.android.library"
            implementationClass = "dev.kestrel.build.AndroidLibraryConventionPlugin"
        }
        register("androidTestApp") {
            id = "kestrel.android.testapp"
            implementationClass = "dev.kestrel.build.AndroidTestAppConventionPlugin"
        }
        register("jvmLibrary") {
            id = "kestrel.jvm.library"
            implementationClass = "dev.kestrel.build.JvmLibraryConventionPlugin"
        }
        register("audit") {
            id = "kestrel.audit"
            implementationClass = "dev.kestrel.build.audit.AuditPlugin"
        }
        register("ktlint") {
            id = "kestrel.ktlint"
            implementationClass = "dev.kestrel.build.lint.KtlintPlugin"
        }
    }
}
