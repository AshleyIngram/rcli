plugins {
  application
  alias(libs.plugins.kotlin.compose)
}

application {
  applicationName = "rcli-demos"
  mainClass.set("codes.ingram.rcli.demos.DemosMainKt")
}

val skikoRuntimeCoordinate: String by rootProject.extra

dependencies {
  implementation(project(":rcli-lib"))
  implementation(project(":rcli-kitty"))
  implementation(libs.androidx.remote.creation.core)
  implementation(libs.androidx.remote.creation.compose)

  runtimeOnly(skikoRuntimeCoordinate)

  testImplementation(libs.kotlinx.coroutines.test)
}

tasks.named<JavaExec>("run") { standardInput = System.`in` }
