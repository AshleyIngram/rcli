plugins {
  application
  alias(libs.plugins.kotlin.compose)
}

application {
  applicationName = "rcli-demos"
  mainClass.set("codes.ingram.rcli.demos.DemosMainKt")
}

dependencies {
  implementation(project(":rcli-lib"))
  implementation(libs.androidx.remote.creation.core)
  implementation(libs.androidx.remote.creation.compose)

  testImplementation(libs.kotlinx.coroutines.test)
}

tasks.named<JavaExec>("run") { standardInput = System.`in` }
