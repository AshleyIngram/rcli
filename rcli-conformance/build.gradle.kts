import org.gradle.process.CommandLineArgumentProvider

plugins {
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.kotlin.serialization)
}

val skikoRuntimeCoordinate: String by rootProject.extra

dependencies {
  implementation(project(":rcli-core"))
  implementation(project(":rcli-ansi"))
  implementation(project(":rcli-kitty"))
  implementation(project(":rcli-tty"))
  implementation(project(":rcli-lib"))
  implementation(libs.androidx.remote.creation.core)
  implementation(libs.androidx.remote.creation.compose)
  implementation(libs.androidx.remote.generator)
  implementation(libs.kotlinx.serialization.json)
  implementation(libs.skiko.awt)
  runtimeOnly(skikoRuntimeCoordinate)

  testImplementation(libs.kotlinx.coroutines.test)
}

val generatedResourcesDir = layout.buildDirectory.dir("generated/resources/rcli-conformance")
val remoteComposeVersionProvider = libs.versions.androidx.remote

val generateConformanceMetadata =
  tasks.register("generateConformanceMetadata") {
    inputs.property("remoteComposeVersion", remoteComposeVersionProvider)
    outputs.dir(generatedResourcesDir)
    doLast {
      val outDir = generatedResourcesDir.get().asFile
      outDir.mkdirs()
      outDir
        .resolve("rcli-conformance.properties")
        .writeText("remoteComposeVersion=${remoteComposeVersionProvider.get()}\n")
    }
  }

sourceSets.named("main") { resources.srcDir(generateConformanceMetadata) }

tasks.withType<Test>().configureEach {
  jvmArgumentProviders.add(
    CommandLineArgumentProvider {
      listOf("-Drcli.expectedRemoteComposeVersion=${remoteComposeVersionProvider.get()}")
    },
  )
}
