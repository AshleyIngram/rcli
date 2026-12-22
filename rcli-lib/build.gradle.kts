plugins { alias(libs.plugins.kotlin.serialization) }

dependencies {
  api(project(":rcli-core"))
  api(project(":rcli-ansi"))
  implementation(libs.kotlinx.serialization.json)

  testImplementation(libs.kotlinx.coroutines.test)
}
