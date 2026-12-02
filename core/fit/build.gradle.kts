plugins {
    alias(libs.plugins.kotlin.jvm)
}

dependencies {
    // Export rebuilds totals and laps with the recording engine, so FIT and watch never disagree.
    api(project(":core:recording"))
    // FIT encoding and decoding (ADR 0009).
    implementation(libs.garmin.fit)
    testImplementation(project(":tools:replay"))
    testImplementation(project(":core:ble"))
}

tasks.withType<Test>().configureEach {
    val traces = rootProject.layout.projectDirectory.dir("testdata/traces")
    inputs.dir(traces).withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("runpro.traces", traces.asFile.absolutePath)
    // ExportVerificationTest leaves FIT files here for the owner's validator and Strava check.
    systemProperty(
        "runpro.fitSamples",
        layout.buildDirectory.dir("fit-samples").get().asFile.absolutePath
    )
}
