plugins {
    kotlin("jvm")
    id("com.gradleup.shadow")
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    implementation(project(":rcli-core"))
    implementation("org.jline:jline:4.7.0")
}

tasks.shadowJar {
    archiveClassifier.set("")
    archiveFileName.set("rcli.jar")
    manifest {
        attributes["Main-Class"] = "rcli.Main"
    }
    mergeServiceFiles()
}

tasks.build {
    dependsOn(tasks.shadowJar)
}
