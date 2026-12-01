plugins {
    alias(libs.plugins.kotlin.jvm)
}

dependencies {
    // The watch outbox sends only verified exports and deletes a journal through them (R3, ADR 0010).
    api(project(":core:fit"))
    testImplementation(libs.garmin.fit)
    testImplementation(project(":tools:replay"))
}

// The structured workout fixtures must load as library files (#153, ADR 0025).
val workouts = rootProject.layout.projectDirectory.dir("testdata/workouts")
tasks.withType<Test>().configureEach {
    inputs.dir(workouts).withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("runpro.workouts", workouts.asFile.absolutePath)
}
