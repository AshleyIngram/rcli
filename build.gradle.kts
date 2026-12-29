import com.ncorti.ktfmt.gradle.KtfmtExtension
import io.gitlab.arturbosch.detekt.Detekt
import io.gitlab.arturbosch.detekt.extensions.DetektExtension
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension

plugins {
  alias(libs.plugins.kotlin.jvm) apply false
  alias(libs.plugins.kotlin.compose) apply false
  alias(libs.plugins.kotlin.serialization) apply false
  alias(libs.plugins.ktfmt)
  alias(libs.plugins.detekt) apply false
}

val skikoRuntimeClassifier: String =
  providers
    .gradleProperty("rcli.skikoClassifier")
    .orElse(
      providers.systemProperty("os.name").zip(providers.systemProperty("os.arch")) { osName, osArch
        ->
        val os = osName.lowercase()
        val arch = osArch.lowercase()
        val targetOs =
          when {
            os.contains("mac") || os.contains("darwin") -> "macos"
            os.contains("win") -> "windows"
            os.contains("linux") -> "linux"
            else ->
              throw GradleException(
                "Unsupported OS '$osName' for Skiko runtime; pass -Prcli.skikoClassifier=<os>-<arch>.",
              )
          }
        val targetArch =
          when (arch) {
            "aarch64",
            "arm64" -> "arm64"
            "amd64",
            "x86_64",
            "x64" -> "x64"
            else ->
              throw GradleException(
                "Unsupported arch '$osArch' for Skiko runtime; pass -Prcli.skikoClassifier=<os>-<arch>.",
              )
          }
        "$targetOs-$targetArch"
      },
    )
    .get()

extra["skikoRuntimeClassifier"] = skikoRuntimeClassifier

extra["skikoRuntimeCoordinate"] =
  "org.jetbrains.skiko:skiko-awt-runtime-$skikoRuntimeClassifier:${libs.versions.skiko.get()}"

ktfmt {
  googleStyle()
  removeUnusedImports.set(true)
}

allprojects {
  group = "codes.ingram.rcli"
  version = "0.1.0-SNAPSHOT"
}

subprojects {
  apply(plugin = "org.jetbrains.kotlin.jvm")
  apply(plugin = "com.ncorti.ktfmt.gradle")
  apply(plugin = "io.gitlab.arturbosch.detekt")

  extensions.configure<JavaPluginExtension> {
    toolchain { languageVersion.set(JavaLanguageVersion.of(21)) }
  }

  tasks.withType<JavaCompile>().configureEach { options.release.set(11) }

  extensions.configure<KotlinJvmProjectExtension> {
    jvmToolchain(21)
    compilerOptions {
      jvmTarget.set(JvmTarget.JVM_11)
      allWarningsAsErrors.set(true)
      freeCompilerArgs.addAll("-Xjsr305=strict", "-Xjdk-release=11")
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

  tasks.withType<Detekt>().configureEach { jvmTarget = "11" }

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
