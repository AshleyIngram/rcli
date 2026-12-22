dependencies {
  api(project(":rcli-core"))
  implementation(project(":rcli-ansi"))
  implementation(project(":rcli-kitty"))
  implementation(libs.jline.terminal)
  runtimeOnly(libs.jline.terminal.jni)

  testImplementation(libs.kotlinx.coroutines.test)
}
