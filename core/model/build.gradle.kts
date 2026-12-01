plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

dependencies {
    // Exposed through ModelJson and the @Serializable model types.
    api(libs.kotlinx.serialization.json)
}

// Structured workout text fixtures, shared with the standalone HTML editor (ADR 0025).
val workouts = rootProject.layout.projectDirectory.dir("testdata/workouts")

tasks.withType<Test>().configureEach {
    inputs.dir(workouts).withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("runpro.workouts", workouts.asFile.absolutePath)
}
