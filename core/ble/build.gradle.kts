plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

dependencies {
    // Parsed measurements become the model's validated samples (BleSamples).
    api(project(":core:model"))
}
