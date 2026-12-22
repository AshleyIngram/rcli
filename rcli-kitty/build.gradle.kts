val skikoRuntimeCoordinate: String by rootProject.extra

dependencies {
  api(project(":rcli-core"))
  implementation(project(":rcli-ansi"))
  implementation(libs.skiko.awt)

  testRuntimeOnly(skikoRuntimeCoordinate)
}
