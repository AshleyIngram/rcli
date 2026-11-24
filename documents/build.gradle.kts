plugins {
    kotlin("jvm") version "2.2.20"
    application
}

kotlin {
    jvmToolchain(21)
}

application {
    mainClass.set("rcli.documents.GenerateFixturesKt")
}

dependencies {
    implementation("androidx.compose.remote:remote-creation-core:1.0.0-alpha24")
    implementation("androidx.compose.remote:remote-creation-jvm:1.0.0-alpha24")
}

// Fixture generator only. Not part of the player distribution.
