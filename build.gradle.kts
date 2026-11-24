plugins {
    kotlin("jvm") version "2.2.20" apply false
    id("com.gradleup.shadow") version "8.3.9" apply false
}

allprojects {
    group = "dev.rcli"
    version = "0.1.0"
}

subprojects {
    repositories {
        google()
        mavenCentral()
    }
}
