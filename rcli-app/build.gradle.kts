plugins { application }

application {
  applicationName = "rcli"
  mainClass.set("dev.rcli.app.MainKt")
}

dependencies {
  implementation(project(":rcli-lib"))
  implementation(project(":rcli-tty"))
  implementation(project(":rcli-kitty"))
  implementation(libs.clikt)
  implementation(libs.androidx.remote.creation.core)
  implementation(libs.androidx.remote.creation.compose)
}
