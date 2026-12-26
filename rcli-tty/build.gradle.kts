dependencies {
  api(project(":rcli-core"))
  api(project(":rcli-ansi"))
  implementation(libs.jline.terminal)
  runtimeOnly(libs.jline.terminal.jni)

  testImplementation(libs.kotlinx.coroutines.test)
}
