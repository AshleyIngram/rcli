plugins { alias(libs.plugins.kotlin.serialization) }

val skikoRuntimeClassifier: String by rootProject.extra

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
  runtimeOnly(
    "org.jetbrains.skiko:skiko-awt-runtime-$skikoRuntimeClassifier:${libs.versions.skiko.get()}",
  )

  testImplementation(libs.kotlinx.coroutines.test)
}
