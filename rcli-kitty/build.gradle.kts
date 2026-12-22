val skikoRuntimeClassifier: String by rootProject.extra

dependencies {
  api(project(":rcli-core"))
  implementation(project(":rcli-ansi"))
  implementation(libs.skiko.awt)
  runtimeOnly(
    "org.jetbrains.skiko:skiko-awt-runtime-$skikoRuntimeClassifier:${libs.versions.skiko.get()}",
  )
}
