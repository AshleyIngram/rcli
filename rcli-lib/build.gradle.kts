plugins { alias(libs.plugins.kotlin.serialization) }

kotlin { explicitApi() }

dependencies {
  api(project(":rcli-core"))
  api(project(":rcli-ansi"))
  api(project(":rcli-tty"))
  implementation(libs.kotlinx.serialization.json)

  testImplementation(libs.kotlinx.coroutines.test)
}
