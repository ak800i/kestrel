plugins {
    id("kestrel.jvm.library")
    id("org.jetbrains.kotlin.plugin.serialization")
    `java-test-fixtures`
}

// The store of customizations and its trust rules (main spec 22.3 and 22.10; plan 8C): the items, revisions and
// candidates, the formats, the write gate, the review's diff, the import's checks and the guidance from a pin, over the
// port CustomizationRows that :app binds to :core:privacy. Plain Kotlin, so that every rule runs in JVM tests; it
// implements :core:agent's GuidancePort and never depends on :core:conversation, :core:privacy or :app. Its test
// fixtures (the rows in memory) use only Kotlin and coroutines, so that :app's JVM tests can use them too.
dependencies {
    api(project(":core:agent"))
    api(project(":core:safety"))
    implementation(project(":core:commands"))
    implementation(libs.snakeyaml.engine)
    implementation(libs.java.diff.utils)
    // A skill's SKILL.md links are read as CommonMark reads them, with the project's one Markdown reader (plan 8F; B74).
    implementation(libs.jetbrains.markdown)
    // A zip's central directory says whether an entry is a symbolic link; java.util.zip does not read it (spec 22.3.8).
    implementation(libs.commons.compress)
    api(libs.kotlinx.coroutines.core)
    api(libs.kotlinx.serialization.json)
    testFixturesApi(libs.kotlinx.coroutines.core)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}

tasks.test {
    // EvalFixturesTest reads the repository's fixtures of eval/customizations by Kestrel's own formats (plan 8F).
    val fixtures = rootProject.layout.projectDirectory.dir("eval/customizations")
    inputs.files(fileTree(fixtures)).withPathSensitivity(PathSensitivity.RELATIVE).withPropertyName("evalFixtures")
    systemProperty("kestrel.evalFixtures", fixtures.asFile.absolutePath)
    // PackageDependenciesTest reads the module's own sources for the packages' direction (plan 8H's whole-plan review).
    val sources = layout.projectDirectory.dir("src/main/kotlin")
    inputs.files(fileTree(sources)).withPathSensitivity(PathSensitivity.RELATIVE).withPropertyName("customizationSources")
    systemProperty("kestrel.customizationSources", sources.asFile.absolutePath)
}
