plugins {
  application
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.kotlin.serialization)
}

val skikoRuntimeCoordinate: String by rootProject.extra

application {
  applicationName = "rcli"
  mainClass.set("codes.ingram.rcli.app.MainKt")
}

dependencies {
  implementation(project(":rcli-lib"))
  implementation(project(":rcli-tty"))
  implementation(project(":rcli-kitty"))
  implementation(libs.clikt)
  implementation(libs.kotlinx.coroutines.core)
  implementation(libs.kotlinx.serialization.json)
  implementation(libs.androidx.remote.creation.core)
  implementation(libs.androidx.remote.creation.compose)
  runtimeOnly(skikoRuntimeCoordinate)
}
