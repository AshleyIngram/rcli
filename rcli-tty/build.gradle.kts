dependencies {
  api(project(":rcli-core"))
  implementation(libs.jline.terminal)
  runtimeOnly(libs.jline.terminal.jni)

  testImplementation(libs.kotlinx.coroutines.test)
}
