import com.ncorti.ktfmt.gradle.KtfmtExtension
import io.gitlab.arturbosch.detekt.extensions.DetektExtension
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension

plugins {
  alias(libs.plugins.kotlin.jvm) apply false
  alias(libs.plugins.kotlin.serialization) apply false
  alias(libs.plugins.ktfmt)
  alias(libs.plugins.detekt) apply false
}

val skikoRuntimeClassifier: String = run {
  val osName = System.getProperty("os.name").lowercase()
  val osArch = System.getProperty("os.arch").lowercase()
  val targetOs =
    when {
      osName.contains("mac") || osName.contains("darwin") -> "macos"
      osName.contains("win") -> "windows"
      else -> "linux"
    }
  val targetArch =
    when (osArch) {
      "aarch64",
      "arm64" -> "arm64"
      else -> "x64"
    }
  "$targetOs-$targetArch"
}

extra["skikoRuntimeClassifier"] = skikoRuntimeClassifier

ktfmt {
  googleStyle()
  removeUnusedImports.set(true)
}

allprojects {
  group = "dev.rcli"
  version = "0.1.0-SNAPSHOT"
}

subprojects {
  apply(plugin = "org.jetbrains.kotlin.jvm")
  apply(plugin = "com.ncorti.ktfmt.gradle")
  apply(plugin = "io.gitlab.arturbosch.detekt")

  extensions.configure<JavaPluginExtension> {
    toolchain { languageVersion.set(JavaLanguageVersion.of(21)) }
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }

  extensions.configure<KotlinJvmProjectExtension> {
    jvmToolchain(21)
    compilerOptions {
      jvmTarget.set(JvmTarget.JVM_11)
      allWarningsAsErrors.set(true)
      freeCompilerArgs.addAll("-Xjsr305=strict")
    }
  }

  extensions.configure<KtfmtExtension> {
    googleStyle()
    removeUnusedImports.set(true)
  }

  extensions.configure<DetektExtension> {
    buildUponDefaultConfig = true
    allRules = false
    config.setFrom(rootProject.file("config/detekt/detekt.yml"))
    parallel = true
  }

  dependencies {
    val testImplementation by configurations
    val testRuntimeOnly by configurations
    testImplementation(platform(rootProject.libs.junit.bom))
    testImplementation(rootProject.libs.junit.jupiter)
    testImplementation(rootProject.libs.kotlin.test.junit5)
    testImplementation(rootProject.libs.truth)
    testRuntimeOnly(rootProject.libs.junit.platform.launcher)
  }

  tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    testLogging { events("failed", "skipped") }
  }
}
